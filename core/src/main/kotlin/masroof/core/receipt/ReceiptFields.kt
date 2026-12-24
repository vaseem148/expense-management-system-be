package masroof.core.receipt

import kotlinx.datetime.LocalDate
import masroof.core.money.Money

/**
 * Something that was read. [confidence] goes from 0 to 100. What is not [sure] is marked in the form, and a person looks at it: a wrong
 * value that says it is sure is the worst mistake that a reader can make.
 */
data class Found<out T>(
    val value: T,
    val confidence: Int,
) {
    val sure: Boolean get() = confidence >= SURE

    companion object {
        const val SURE = 80

        fun <T> of(
            value: T,
            confidence: Int,
        ): Found<T> = Found(value, confidence.coerceIn(1, 99))
    }
}

data class FoundLine(
    val text: String,
    val quantity: Int?,
    val total: Money?,
)

/** complete: merchant, day and total are sure. nothing: none of the three was found. */
enum class ReadingOutcome { complete, partial, nothing }

/** What stands on a receipt, as far as it could be read. What was not found is null: nothing is ever made up to fill a field. */
data class ReceiptFields(
    val merchant: Found<String>? = null,
    val spentOn: Found<LocalDate>? = null,
    val total: Found<Money>? = null,
    val vat: Found<Money>? = null,
    val trn: Found<String>? = null,
    val invoiceNumber: Found<String>? = null,
    val invoiceKind: InvoiceKind = InvoiceKind.none,
    /** Null when the receipt does not say. */
    val paidInCash: Boolean? = null,
    val lines: List<FoundLine> = emptyList(),
) {
    val outcome: ReadingOutcome
        get() {
            val main = listOf(merchant, spentOn, total)
            return when {
                main.all { it?.sure == true } -> ReadingOutcome.complete
                main.all { it == null } -> ReadingOutcome.nothing
                else -> ReadingOutcome.partial
            }
        }
}

/** A shop that somebody bought from before. */
data class KnownMerchant(
    val name: String,
    val trn: String? = null,
)

/** What is known before a receipt is read. It helps to judge what stands there; it never fills a field by itself. */
data class ReaderHints(
    val today: LocalDate,
    /** Our own company, in every way in which it is written: the customer of an invoice, never its supplier. */
    val ownNames: List<String> = emptyList(),
    val ownTrn: String? = null,
    val knownMerchants: List<KnownMerchant> = emptyList(),
)
