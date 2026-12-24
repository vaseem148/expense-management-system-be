package masroof.core.rule

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import masroof.core.calendar.Holidays
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Grade
import masroof.core.rule.RuleCode.category_blocked
import masroof.core.rule.RuleCode.closed_day
import masroof.core.rule.RuleCode.duplicate_receipt
import masroof.core.rule.RuleCode.over_limit
import masroof.core.rule.RuleCode.paid_by_card
import masroof.core.rule.RuleCode.receipt_missing
import masroof.core.rule.RuleCode.split_purchase
import masroof.core.rule.RuleCode.too_old
import masroof.core.rule.RuleCode.unusual_amount
import kotlin.uuid.Uuid

/** The person whose expenses are checked. */
data class Spender(
    val id: Uuid,
    val grade: Grade,
)

/**
 * The rules of the company with their settings. `check` is the one place that says what is right or wrong about an expense: the form asks it
 * while somebody types, it is asked again when a claim is handed in, and again when somebody approves it.
 */
class RuleBook(
    rules: List<Rule>,
    private val holidays: Holidays,
) {
    private val byCode = rules.associateBy(Rule::code)

    /** The rule, when it is switched on. */
    fun rule(code: RuleCode): Rule? = byCode[code]?.takeIf(Rule::active)

    /**
     * What the rules say about each of these expenses, which are one claim (or a single loose expense) of one person. Every expense has an
     * entry, an empty list when there is nothing to say. What stops comes first, and a code comes at most once.
     *
     * `asOf` is the day on which the claim was handed in, and today while it is a draft: a claim does not become too old because the
     * manager is on leave.
     */
    fun check(
        expenses: List<ExpenseFacts>,
        spender: Spender,
        asOf: LocalDate,
        elsewhere: Elsewhere = Elsewhere.nothing,
    ): Map<Uuid, List<Finding>> {
        val scene = Scene(expenses, spender, asOf, elsewhere)
        val paidByCard = rule(paid_by_card)?.let { paymentsClaimedAsOwnMoney(scene, it.settings.days!!) }.orEmpty()
        return expenses.associate { expense ->
            expense.id to
                listOfNotNull(
                    incomplete(expense),
                    by(over_limit) { overLimit(expense, scene, it.limits!!) },
                    by(receipt_missing) { receiptMissing(expense, it.above!!) },
                    by(category_blocked) { categoryBlocked(expense, it.categoryIds!!) },
                    by(closed_day) { closedDay(expense, it, holidays) },
                    by(too_old) { tooOld(expense, asOf, it.days!!) },
                    rule(duplicate_receipt)?.let { duplicateReceipt(expense, scene, it) },
                    by(paid_by_card) { paidByCard[expense.id] },
                    by(split_purchase) { settings ->
                        rule(over_limit)?.let { splitPurchase(expense, scene, settings.days!!, it.settings.limits!!) }
                    },
                    by(unusual_amount) { unusualAmount(expense, elsewhere, it.strictness!!, it.minCount!!) },
                ).sortedWith(compareBy(Finding::severity, Finding::code))
        }
    }

    /** How far back `Elsewhere` has to reach for these expenses. */
    fun looksBackTo(
        expenses: List<ExpenseFacts>,
        asOf: LocalDate,
    ): LocalDate {
        val firstDay = expenses.minOfOrNull(ExpenseFacts::spentOn) ?: asOf
        return listOfNotNull(
            firstDay,
            rule(duplicate_receipt)?.let { asOf.minus(it.settings.days!!, DateTimeUnit.DAY) },
            rule(paid_by_card)?.let { firstDay.minus(it.settings.days!!, DateTimeUnit.DAY) },
            rule(split_purchase)?.let { firstDay.minus(it.settings.days!!, DateTimeUnit.DAY) },
        ).min()
    }

    /** The finding of a rule that is switched on, with the severity that the administrator gave it. */
    private fun by(
        code: RuleCode,
        details: (RuleSettings) -> FindingDetails?,
    ): Finding? = rule(code)?.let { rule -> details(rule.settings)?.let { Finding(code.finding, rule.severity, it) } }
}

/** One claim and everything around it. */
internal class Scene(
    val claim: List<ExpenseFacts>,
    val spender: Spender,
    val asOf: LocalDate,
    val elsewhere: Elsewhere,
) {
    private val claimIds = claim.map(ExpenseFacts::id).toSet()

    /** The claim itself and everything else, each expense once. */
    val everything: List<ExpenseFacts> = claim + elsewhere.expenses.filter { it.id !in claimIds }

    /** Expenses of this person that still count: what was rejected is not paid and uses up no limit. */
    val own: List<ExpenseFacts> = everything.filter { it.ownerId == spender.id && !it.wasRejected }

    /**
     * Whether `other` came first. What was handed in earlier comes before what was handed in later, and all of that before what is still with
     * its owner; among those the one that was written down first. So a finding stands at the later one, and nothing that was approved
     * gets a new finding because of something that comes after it.
     */
    fun cameFirst(
        other: ExpenseFacts,
        expense: ExpenseFacts,
    ): Boolean = other.id != expense.id && turn.compare(other, expense) < 0

    private companion object {
        val turn: Comparator<ExpenseFacts> =
            compareBy<ExpenseFacts, kotlin.time.Instant?>(nullsLast()) { it.claim?.submittedAt }
                .thenBy(ExpenseFacts::capturedAt)
                .thenBy { it.id.toString() }
    }
}

internal val ExpenseFacts.wasRejected: Boolean get() = claim?.state == masroof.core.claim.ClaimState.rejected
