package masroof.core.rule

import kotlinx.datetime.LocalDate
import masroof.core.expense.ExpenseFacts
import masroof.core.money.Money
import kotlin.math.max
import kotlin.uuid.Uuid

/** A payment with a company card, as the bank reports it. */
data class CardPaymentFacts(
    val id: Uuid,
    /** The person who carries the card. */
    val holderId: Uuid,
    /** As the bank writes it: "SQ *KARAK HOUSE". */
    val merchant: String,
    val happenedOn: LocalDate,
    /** In the currency of the merchant. */
    val amount: Money,
    /** What the bank takes, in dirhams, without its fee. */
    val billed: Money,
    /** The expense that is pinned to it. */
    val expenseId: Uuid? = null,
    val isPrivate: Boolean = false,
)

/**
 * What a kind of expense usually costs: the median of past amounts and the median of the distances from it (MAD), in fils and for one unit
 * (a night, a person). Medians, because one conference in Singapore must not move what is usual.
 */
data class Spread(
    val median: Long,
    val mad: Long,
    val count: Int,
) {
    companion object {
        /** `amounts` are for one unit each. Null when there is nothing. */
        fun of(amounts: List<Long>): Spread? {
            if (amounts.isEmpty()) return null
            val middle = median(amounts)
            return Spread(middle, median(amounts.map { Math.abs(it - middle) }), amounts.size)
        }

        fun ofExpenses(expenses: Iterable<ExpenseFacts>): Spread? = of(expenses.map(::perUnit))

        /** What one unit of this expense cost, in fils. */
        fun perUnit(expense: ExpenseFacts): Long = expense.amountAed.amount / max(1, expense.units)

        private fun median(values: List<Long>): Long {
            val sorted = values.sorted()
            val half = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[half] else (sorted[half - 1] + sorted[half]) / 2
        }
    }
}

/** What is usual in one category: for this person, and for the whole company. */
data class Usual(
    val person: Spread?,
    val company: Spread?,
)

/**
 * Everything outside of the claim that can matter for it. The service looks it up; `RuleBook.looksBackTo` says how far back.
 *
 * - `expenses`: all other expenses of the person since that day, and those of other people that were handed in and have the same file, a
 *   similar picture or the same invoice number. More than needed does no harm.
 * - `payments`: the payments with the cards of this person since that day.
 * - `usual`: by the id of the category, from the last twelve months without the claim itself.
 */
data class Elsewhere(
    val expenses: List<ExpenseFacts> = emptyList(),
    val payments: List<CardPaymentFacts> = emptyList(),
    val usual: Map<Uuid, Usual> = emptyMap(),
) {
    companion object {
        val nothing = Elsewhere()
    }
}
