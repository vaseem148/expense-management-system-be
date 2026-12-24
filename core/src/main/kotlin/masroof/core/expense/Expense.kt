package masroof.core.expense

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import masroof.core.claim.ClaimState
import masroof.core.money.Money
import masroof.core.receipt.InvoiceKind
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Whose money it was. Only `own_money` is paid back. */
enum class PaidWith { own_money, company_card }

/** The grades of the company. A limit can be different for each. */
enum class Grade { associate, consultant, principal, partner }

enum class Role { employee, manager, finance, admin }

/** What the receipt says about itself, as it was read or typed. `vat` is in the currency of the receipt, null when it shows none. */
@Serializable
data class Invoice(
    val kind: InvoiceKind = InvoiceKind.none,
    val number: String = "",
    val trn: String = "",
    val vat: Money? = null,
) {
    companion object {
        val none = Invoice()
    }
}

/** What is behind an expense. Both hashes are null for a receipt of the demo company, which is drawn when somebody looks at it. */
data class ReceiptFacts(
    val id: Uuid,
    /** SHA-256 of the file as it was sent, in hexadecimal digits. */
    val fileHash: String? = null,
    val pictureHash: PictureHash? = null,
)

/** Where an expense stands on its way. Null in the expense when it is loose. */
data class InClaim(
    val claimId: Uuid,
    /** "C-2026-00418"; null while it was never handed in. */
    val number: String?,
    val state: ClaimState,
    /** When it was handed in the last time; null for a draft. */
    val submittedAt: Instant?,
)

/**
 * What the engine has to know of an expense. The same facts go into the rules, the judgement about the VAT and the matching with card payments.
 * Texts are as they were typed.
 */
data class ExpenseFacts(
    val id: Uuid,
    val ownerId: Uuid,
    val merchant: String,
    val spentOn: LocalDate,
    /** The total on the receipt with VAT and tip, in the currency of the receipt. */
    val amount: Money,
    /** The same in dirhams at the rate of the day. */
    val amountAed: Money,
    val category: Category?,
    val capturedAt: Instant,
    val purpose: String = "",
    val paidWith: PaidWith = PaidWith.own_money,
    val paidInCash: Boolean = false,
    /** People at the table or nights, as the category says; else 1. */
    val units: Int = 1,
    val attendees: String = "",
    val invoice: Invoice = Invoice.none,
    val justification: String = "",
    val receipt: ReceiptFacts? = null,
    val claim: InClaim? = null,
    /** The card payment that belongs to it. */
    val transactionId: Uuid? = null,
)
