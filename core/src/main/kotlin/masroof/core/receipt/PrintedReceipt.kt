package masroof.core.receipt

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.serialization.Serializable

/** Not a tax invoice, a simplified one (name, TRN, day, VAT), or a full one (also a number, unit prices and the customer). */
@Serializable
enum class InvoiceKind { none, simplified, full }

/** Which languages are printed. Most tills in Dubai print `both`. */
@Serializable
enum class PaperLanguage { english, arabic, both }

/** The narrow strip of a till, or a page of an accounting program. */
@Serializable
enum class Paper { strip, page }

@Serializable
enum class PaidHow { cash, card, transfer }

/**
 * A receipt as data: what a till or an accounting program prints. The pictures of the demo are drawn from it, and when the
 * reader is measured it is the truth that has to be found again.
 *
 * Sums are whole numbers of the smallest unit of [currency]. They stand here as they are printed, and nothing checks them:
 * real receipts are wrong too, and one of the samples is wrong on purpose.
 *
 * It is stored as JSON for the receipts of the demo company, so a new field needs a default.
 */
@Serializable
data class PrintedReceipt(
    val merchant: PrintedMerchant,
    val day: LocalDate,
    val total: Long,
    val lines: List<PrintedLine>,
    val time: LocalTime? = null,
    val number: String? = null,
    val kind: InvoiceKind = InvoiceKind.simplified,
    val currency: String = "AED",
    /** Between the lines and the total: service charge, tourism fee, tip, or a discount below zero. */
    val charges: List<PrintedLine> = emptyList(),
    /** The sum without VAT, null when the paper does not show it. */
    val net: Long? = null,
    /** Null when the paper shows no VAT. */
    val vat: Long? = null,
    val vatPercent: Int = 5,
    val payment: PrintedPayment? = null,
    /** Who the invoice is for. A full tax invoice has to name the customer. */
    val customer: PrintedCustomer? = null,
    val language: PaperLanguage = PaperLanguage.english,
    val paper: Paper = Paper.strip,
    /** Font, words and order of the paper. Null: always the same for the same merchant, as a real till. */
    val look: Int? = null,
)

/** Names of places and streets may be real, companies and TRNs are made up. */
@Serializable
data class PrintedMerchant(
    val name: String,
    val nameAr: String? = null,
    val address: String? = null,
    val addressAr: String? = null,
    /** As it is printed, normally 15 digits. */
    val trn: String? = null,
    val phone: String? = null,
)

@Serializable
data class PrintedLine(
    val text: String,
    val total: Long,
    val textAr: String? = null,
    val quantity: Int = 1,
)

@Serializable
data class PrintedPayment(
    val how: PaidHow,
    /** Cash that was handed over; what is above the total is printed as change. */
    val given: Long? = null,
    /** The last four digits of the card. */
    val cardEnding: String? = null,
)

@Serializable
data class PrintedCustomer(
    val name: String,
    val address: String? = null,
    val trn: String? = null,
)
