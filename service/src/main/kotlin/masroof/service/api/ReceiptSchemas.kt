package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import masroof.core.money.Money
import masroof.core.receipt.InvoiceKind
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Serializable
data class SampleRequest(
    val id: Uuid,
    val sample: SampleId,
)

enum class ReadingState { waiting, reading, done, failed }

enum class ReadingEngine { claude, ocr, pdf_text }

/** Why Claude did not read a receipt although there is a key. */
enum class ReadingFallback { slow, refused, down, daily_limit }

enum class ReadingOutcome { complete, partial, nothing }

@Serializable
data class ReadText(
    val value: String,
    val confidence: Int,
    val sure: Boolean,
)

@Serializable
data class ReadDay(
    val value: LocalDate,
    val confidence: Int,
    val sure: Boolean,
)

@Serializable
data class ReadMoney(
    val value: Money,
    val confidence: Int,
    val sure: Boolean,
)

@Serializable
data class ReadLine(
    val text: String,
    val quantity: Int?,
    val total: Money?,
)

enum class SuggestionSource { my_history, company_history, merchant_words, receipt_words }

@Serializable
data class CategorySuggestion(
    val categoryId: Uuid,
    val why: SuggestionSource,
    val confidence: Int,
)

/** What was read from a receipt; stored as it is in `receipt.reading`. */
@Serializable
data class Reading(
    val engine: ReadingEngine,
    val fallback: ReadingFallback?,
    val outcome: ReadingOutcome,
    val tookMs: Int,
    val merchant: ReadText?,
    val spentOn: ReadDay?,
    val total: ReadMoney?,
    val vat: ReadMoney?,
    val trn: ReadText?,
    val invoiceNumber: ReadText?,
    val invoiceKind: InvoiceKind,
    val paidInCash: Boolean?,
    val lines: List<ReadLine>,
    val category: CategorySuggestion?,
)

@Serializable
data class DuplicateReceipt(
    val receiptId: Uuid,
    val expenseId: Uuid?,
)

@Serializable
data class Receipt(
    val id: Uuid,
    val state: ReadingState,
    val mediaType: String,
    val pages: Int,
    val width: Int,
    val height: Int,
    val sample: SampleId?,
    val capturedAt: Instant,
    val expenseId: Uuid?,
    val duplicateOf: DuplicateReceipt?,
    val reading: Reading?,
)
