package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import masroof.core.expense.Invoice
import masroof.core.expense.PaidWith
import masroof.core.money.Money
import masroof.core.rule.Finding
import masroof.core.rule.FindingCounts
import masroof.core.vat.VatDecision
import masroof.core.vat.VatReason
import masroof.core.vat.VatStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What a person fills in, whether the expense is new or changed. */
interface ExpenseFields {
    val merchant: String
    val spentOn: LocalDate
    val amount: MoneyInput
    val categoryId: Uuid?
    val purpose: String
    val paidWith: PaidWith
    val paidInCash: Boolean
    val units: Int
    val attendees: String
    val invoice: Invoice
    val justification: String
    val receiptId: Uuid?
}

@Serializable
data class NewExpense(
    val id: Uuid,
    val capturedAt: Instant,
    override val merchant: String,
    override val spentOn: LocalDate,
    override val amount: MoneyInput,
    override val categoryId: Uuid?,
    override val purpose: String,
    override val paidWith: PaidWith,
    override val paidInCash: Boolean,
    override val units: Int,
    override val attendees: String,
    override val invoice: Invoice,
    override val justification: String,
    override val receiptId: Uuid?,
) : ExpenseFields

@Serializable
data class ExpenseUpdate(
    val version: Int,
    override val merchant: String,
    override val spentOn: LocalDate,
    override val amount: MoneyInput,
    override val categoryId: Uuid?,
    override val purpose: String,
    override val paidWith: PaidWith,
    override val paidInCash: Boolean,
    override val units: Int,
    override val attendees: String,
    override val invoice: Invoice,
    override val justification: String,
    override val receiptId: Uuid?,
) : ExpenseFields

@Serializable
data class VatDecided(
    val decision: VatDecision,
    val note: String,
    val by: PersonRef,
    val at: Instant,
)

@Serializable
data class VatView(
    val status: VatStatus,
    val onReceipt: Money,
    val reclaimed: Money,
    val reasons: List<VatReason>,
    val decision: VatDecided?,
)

/** `none` takes a decision back. */
enum class VatDecisionWanted { reclaim, refuse, none }

@Serializable
data class VatDecisionRequest(
    val decision: VatDecisionWanted,
    val note: String,
    val version: Int,
)

/** What the rules and the VAT say to an expense that is not saved yet. */
@Serializable
data class ExpenseCheck(
    val amountAed: Money,
    val rateMicro: Long,
    val rateDay: LocalDate,
    val findings: List<Finding>,
    val vat: VatView,
    val category: CategorySuggestion?,
)

@Serializable
data class ExpenseSummary(
    val id: Uuid,
    val owner: PersonRef,
    val merchant: String,
    val spentOn: LocalDate,
    val amount: Money,
    val amountAed: Money,
    val categoryId: Uuid?,
    val paidWith: PaidWith,
    val claim: ClaimRef?,
    val findings: FindingCounts,
    val vatStatus: VatStatus,
    val receiptId: Uuid?,
    val createdAt: Instant,
    val version: Int,
)

@Serializable
data class Expense(
    val id: Uuid,
    val owner: PersonRef,
    override val merchant: String,
    override val spentOn: LocalDate,
    override val amount: MoneyInput,
    override val categoryId: Uuid?,
    override val purpose: String,
    override val paidWith: PaidWith,
    override val paidInCash: Boolean,
    override val units: Int,
    override val attendees: String,
    override val invoice: Invoice,
    override val justification: String,
    override val receiptId: Uuid?,
    val amountAed: Money,
    val rateMicro: Long,
    val rateDay: LocalDate,
    val vat: VatView,
    val findings: List<Finding>,
    val claim: ClaimRef?,
    val transactionId: Uuid?,
    val editable: Boolean,
    val capturedAt: Instant,
    val createdAt: Instant,
    val updatedAt: Instant,
    val version: Int,
) : ExpenseFields
