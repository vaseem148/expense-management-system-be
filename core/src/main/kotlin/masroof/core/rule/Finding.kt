@file:OptIn(ExperimentalSerializationApi::class)

package masroof.core.rule

import kotlinx.datetime.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import masroof.core.LocalText
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Grade
import masroof.core.money.Money
import kotlin.uuid.Uuid

/** `stop`: it cannot be handed in like this. `warn`: one sentence of explanation is needed. `inform`: good to know. */
enum class Severity {
    stop,
    warn,
    inform,
    ;

    fun atMost(limit: Severity): Severity = if (this < limit) limit else this
}

/** The nine rules, and `incomplete` for what is missing in the form. */
enum class FindingCode {
    over_limit,
    receipt_missing,
    category_blocked,
    closed_day,
    too_old,
    duplicate_receipt,
    paid_by_card,
    split_purchase,
    unusual_amount,
    incomplete,
}

/** `day`: all expenses of a category on one day together. */
enum class LimitPer { expense, person, night, day }

/** Why two receipts are taken for the same one, or whose habit an amount was compared with. */
enum class FindingBasis { same_file, same_picture, same_invoice, same_purchase, person, company }

/** The fields of the form that can be missing. */
enum class MissingField { merchant, category, purpose, attendees, units }

/** Another expense that a finding speaks of. */
@Serializable
data class OtherExpense(
    val expenseId: Uuid,
    val merchant: String,
    val spentOn: LocalDate,
    val amount: Money,
    val claimNumber: String?,
    /** Whose it is. Only for `Finding.seenBy`; it never leaves the server. */
    @EncodeDefault(NEVER) val ownerId: Uuid? = null,
) {
    companion object {
        fun of(expense: ExpenseFacts): OtherExpense =
            OtherExpense(expense.id, expense.merchant, expense.spentOn, expense.amount, expense.claim?.number, expense.ownerId)
    }
}

/** The numbers of a finding. Which code carries which is a table in the contract; what does not belong to a code is not there at all. */
@Serializable
data class FindingDetails(
    @EncodeDefault(NEVER) val amount: Money? = null,
    @EncodeDefault(NEVER) val limit: Money? = null,
    @EncodeDefault(NEVER) val over: Money? = null,
    @EncodeDefault(NEVER) val limitEach: Money? = null,
    @EncodeDefault(NEVER) val units: Int? = null,
    @EncodeDefault(NEVER) val per: LimitPer? = null,
    @EncodeDefault(NEVER) val grade: Grade? = null,
    @EncodeDefault(NEVER) val categoryId: Uuid? = null,
    @EncodeDefault(NEVER) val day: LocalDate? = null,
    @EncodeDefault(NEVER) val holiday: LocalText? = null,
    @EncodeDefault(NEVER) val weekday: Int? = null,
    @EncodeDefault(NEVER) val days: Int? = null,
    @EncodeDefault(NEVER) val maxDays: Int? = null,
    @EncodeDefault(NEVER) val basis: FindingBasis? = null,
    @EncodeDefault(NEVER) val other: OtherExpense? = null,
    @EncodeDefault(NEVER) val others: List<OtherExpense>? = null,
    @EncodeDefault(NEVER) val otherPerson: Boolean? = null,
    @EncodeDefault(NEVER) val transactionId: Uuid? = null,
    @EncodeDefault(NEVER) val total: Money? = null,
    @EncodeDefault(NEVER) val count: Int? = null,
    @EncodeDefault(NEVER) val usual: Money? = null,
    @EncodeDefault(NEVER) val times: Int? = null,
    @EncodeDefault(NEVER) val fields: List<MissingField>? = null,
)

/** One sentence of the rules, as a code with its numbers. The app makes the sentence in the language of the reader. */
@Serializable
data class Finding(
    val code: FindingCode,
    val severity: Severity,
    val details: FindingDetails,
) {
    /**
     * The finding as this reader may see it. An expense of somebody whom the reader may not see becomes `otherPerson`, without a name, a
     * day or an amount. Keep the finding of the check in the database and pass it through here on its way out.
     */
    fun seenBy(maySee: (ownerId: Uuid) -> Boolean): Finding {
        val other = details.other
        val hidden = other?.ownerId != null && !maySee(other.ownerId)
        return copy(
            details =
                details.copy(
                    other = if (hidden) null else other?.copy(ownerId = null),
                    otherPerson = if (hidden) true else details.otherPerson,
                    others = details.others?.filter { it.ownerId == null || maySee(it.ownerId) }?.map { it.copy(ownerId = null) },
                ),
        )
    }
}

/** How many findings of each severity. */
@Serializable
data class FindingCounts(
    val stop: Int = 0,
    val warn: Int = 0,
    val inform: Int = 0,
) {
    /** Nothing that stops or warns: such claims can be approved together. */
    val isClean: Boolean get() = stop == 0 && warn == 0

    operator fun plus(other: FindingCounts) = FindingCounts(stop + other.stop, warn + other.warn, inform + other.inform)

    companion object {
        fun of(findings: Iterable<Finding>): FindingCounts =
            findings.fold(FindingCounts()) { counts, finding ->
                when (finding.severity) {
                    Severity.stop -> counts.copy(stop = counts.stop + 1)
                    Severity.warn -> counts.copy(warn = counts.warn + 1)
                    Severity.inform -> counts.copy(inform = counts.inform + 1)
                }
            }
    }
}
