@file:OptIn(ExperimentalSerializationApi::class)

package masroof.core.match

import kotlinx.datetime.daysUntil
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.money.Money
import masroof.core.money.mulDiv
import masroof.core.rule.CardPaymentFacts
import kotlin.math.abs
import kotlin.uuid.Uuid

enum class MatchReasonCode {
    same_amount,
    tip,
    currency_gap,
    amount_differs,
    same_day,
    days_apart,
    same_merchant,
    similar_merchant,
    other_merchant,
    another_candidate,
}

@Serializable
data class MatchReason(
    val code: MatchReasonCode,
    @EncodeDefault(NEVER) val difference: Money? = null,
    @EncodeDefault(NEVER) val percent: Int? = null,
    @EncodeDefault(NEVER) val days: Int? = null,
)

/** A card payment and an expense that could belong together. */
data class Match(
    val paymentId: Uuid,
    val expenseId: Uuid,
    /** 0 to 100. */
    val score: Int,
    /** Sure enough to be pinned without asking. */
    val sure: Boolean,
    val reasons: List<MatchReason>,
)

/**
 * Which receipt belongs to which card payment. Payments and expenses that come in are those that are still without a partner.
 *
 * A pair begins with 100 points and loses some for everything that does not fit: the amount, the day, the name. `assign` then looks at all
 * payments of a person at once and finds the pairs that together have the most points. A pair is sure when it fits very well and when no
 * other solution comes close.
 */
object Matching {
    /**
     * The best assignment of all at once, one to one. A payment for which nothing fits is not in the list.
     *
     * `refused`: pairs (payment, expense) that a person has taken apart or refused. They never come back, and the others are assigned as if
     * they did not exist.
     */
    fun assign(
        payments: List<CardPaymentFacts>,
        expenses: List<ExpenseFacts>,
        refused: Set<Pair<Uuid, Uuid>> = emptySet(),
    ): List<Match> {
        // always the same order, so that a tie is decided in the same way every time
        val rows = payments.sortedWith(compareBy({ it.happenedOn }, { it.id.toString() }))
        val columns = expenses.sortedWith(compareBy({ it.spentOn }, { it.capturedAt }, { it.id.toString() }))
        if (rows.isEmpty() || columns.isEmpty()) return emptyList()
        val fits =
            rows.map { payment ->
                columns.map { expense ->
                    if ((payment.id to expense.id) in
                        refused
                    ) {
                        null
                    } else {
                        fit(payment, expense)?.takeIf { it.score >= SUGGESTED }
                    }
                }
            }
        // Behind the expenses every payment has a place of its own that means "nothing": it costs as much as the worst pair that is still suggested.
        val cost =
            Array(rows.size) { row ->
                LongArray(columns.size + rows.size) { column ->
                    when {
                        column < columns.size -> fits[row][column]?.let { 100L - it.score } ?: Assignment.FORBIDDEN
                        column == columns.size + row -> 100L - SUGGESTED + 1
                        else -> Assignment.FORBIDDEN
                    }
                }
            }
        val assignment = Assignment(cost)
        return assignment.columnOfRow().withIndex().mapNotNull { (row, column) ->
            val fit = fits[row].getOrNull(column) ?: return@mapNotNull null
            val regret = assignment.regret(row)
            val close = regret < if (fit.isPerfect) 1 else CLEAR_LEAD
            val rivals =
                fits[row].filterIndexed { index, _ -> index != column } +
                    fits.filterIndexed { index, _ -> index != row }.map { it[column] }
            val nextBest = rivals.filterNotNull().maxOfOrNull(Fit::score)
            Match(
                paymentId = rows[row].id,
                expenseId = columns[column].id,
                score = fit.score,
                sure = fit.isStrong && !close,
                reasons =
                    fit.reasons +
                        listOfNotNull(
                            nextBest?.takeIf { close }?.let { MatchReason(MatchReasonCode.another_candidate, percent = it) },
                        ),
            )
        }
    }

    /** All expenses that could belong to one payment, the best first. Never `sure`: that needs a look at all payments. */
    fun candidates(
        payment: CardPaymentFacts,
        expenses: List<ExpenseFacts>,
        refused: Set<Pair<Uuid, Uuid>> = emptySet(),
        atMost: Int = 5,
    ): List<Match> =
        expenses
            .filter { (payment.id to it.id) !in refused }
            .mapNotNull { expense -> fit(payment, expense)?.takeIf { it.score >= CANDIDATE }?.let { expense to it } }
            .sortedWith(
                compareByDescending<Pair<ExpenseFacts, Fit>> { it.second.score }
                    .thenBy { abs(payment.happenedOn.daysUntil(it.first.spentOn)) }
                    .thenBy { it.first.id.toString() },
            ).take(atMost)
            .map { (expense, fit) -> Match(payment.id, expense.id, fit.score, sure = false, fit.reasons) }

    /** How well two fit that a person has put together, however badly. Null only when they belong to two people. */
    fun compare(
        payment: CardPaymentFacts,
        expense: ExpenseFacts,
    ): Match? = fit(payment, expense)?.let { Match(payment.id, expense.id, it.score, sure = false, it.reasons) }

    private class Fit(
        val score: Int,
        val reasons: List<MatchReason>,
        /** The same amount or the same after the exchange: a tip or another amount needs a person. */
        val amountIsRight: Boolean,
    ) {
        val isPerfect: Boolean get() = score == 100
        val isStrong: Boolean get() =
            amountIsRight && score >= STRONG &&
                reasons.none { it.code == MatchReasonCode.other_merchant }
    }

    private fun fit(
        payment: CardPaymentFacts,
        expense: ExpenseFacts,
    ): Fit? {
        if (payment.holderId != expense.ownerId) return null
        val (amountLoss, amountReason) = compareAmounts(payment, expense)
        val days = abs(payment.happenedOn.daysUntil(expense.spentOn))
        val dayLoss = if (days < DAY_LOSS.size) DAY_LOSS[days] else FAR_AWAY
        val dayReason =
            if (days ==
                0
            ) {
                MatchReason(MatchReasonCode.same_day)
            } else {
                MatchReason(MatchReasonCode.days_apart, days = days.coerceAtMost(MOST_DAYS))
            }
        val likeness = NameLikeness.of(payment.merchant, expense.merchant)
        val (nameLoss, nameReason) =
            when {
                likeness >= NameLikeness.SAME -> {
                    0 to MatchReason(MatchReasonCode.same_merchant)
                }

                likeness >= NameLikeness.SIMILAR -> {
                    (102 - likeness) / 3 to
                        MatchReason(MatchReasonCode.similar_merchant, percent = likeness)
                }

                else -> {
                    OTHER_NAME to MatchReason(MatchReasonCode.other_merchant)
                }
            }
        return Fit(
            score = (100 - amountLoss - dayLoss - nameLoss).coerceAtLeast(0),
            reasons = listOf(amountReason, dayReason, nameReason),
            amountIsRight = amountReason.code == MatchReasonCode.same_amount || amountReason.code == MatchReasonCode.currency_gap,
        )
    }

    /** What the amount costs in points, and what to say about it. */
    private fun compareAmounts(
        payment: CardPaymentFacts,
        expense: ExpenseFacts,
    ): Pair<Int, MatchReason> {
        val sameCurrency = payment.amount.currency == expense.amount.currency
        // two currencies meet in dirhams: what the bank took, and what we made of the receipt
        val paid = if (sameCurrency) payment.amount else payment.billed
        val printed = if (sameCurrency) expense.amount else expense.amountAed
        val difference = Money(abs(paid.amount - printed.amount), paid.currency)
        val tenths = mulDiv(difference.amount, 1000, printed.amount.coerceAtLeast(1)).coerceAtMost(100_000).toInt()
        val percent = mulDiv(difference.amount, 100, printed.amount.coerceAtLeast(1)).coerceAtMost(100).toInt()
        return when {
            sameCurrency && difference.isZero -> {
                0 to MatchReason(MatchReasonCode.same_amount)
            }

            !sameCurrency && tenths <= BANK_RATE -> {
                2 + tenths * 4 / 10 to
                    MatchReason(MatchReasonCode.currency_gap, difference = difference)
            }

            sameCurrency && paid > printed && tenths <= TIP && expense.category?.code in tipped -> {
                12 + percent to MatchReason(MatchReasonCode.tip, difference = difference, percent = percent)
            }

            else -> {
                (40 + tenths / 5) to MatchReason(MatchReasonCode.amount_differs, difference = difference)
            }
        }
    }

    /** From here on a pair is suggested, and may be shown among the candidates. */
    private const val SUGGESTED = 50
    private const val CANDIDATE = 35

    /** From here on it may be pinned without asking, when the next best solution is `CLEAR_LEAD` points worse. */
    private const val STRONG = 90
    private const val CLEAR_LEAD = 10

    /** Points for the days between the receipt and the payment: a hotel takes the money on another day than it prints. */
    private val DAY_LOSS = listOf(0, 3, 6, 10, 15, 20, 26, 32, 38, 44, 50)
    private const val FAR_AWAY = 100
    private const val MOST_DAYS = 60
    private const val OTHER_NAME = 38

    /** In tenths of a percent: banks take up to 4 % more than the middle rate, and a tip is at most a quarter. */
    private const val BANK_RATE = 40
    private const val TIP = 250

    /** Where people leave a tip. */
    private val tipped =
        setOf(
            CategoryCode.client_meal,
            CategoryCode.travel_meal,
            CategoryCode.team_event,
            CategoryCode.taxi,
            CategoryCode.hotel,
            null,
        )
}
