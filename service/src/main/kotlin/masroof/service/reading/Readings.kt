package masroof.service.reading

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import masroof.core.calendar.Dubai
import masroof.core.receipt.Found
import masroof.core.receipt.KnownMerchant
import masroof.core.receipt.ReaderHints
import masroof.core.receipt.ReceiptFields
import masroof.service.api.CategorySuggestion
import masroof.service.api.ReadDay
import masroof.service.api.ReadLine
import masroof.service.api.ReadMoney
import masroof.service.api.ReadText
import masroof.service.api.Reading
import masroof.service.api.ReadingEngine
import masroof.service.api.ReadingFallback
import masroof.service.api.ReadingOutcome
import masroof.service.api.SampleId
import masroof.service.db.CompanyTable
import masroof.service.db.ExpenseTable
import masroof.service.db.ReceiptTable
import masroof.service.db.Store
import masroof.service.files.FileType
import masroof.service.receipt.ReceiptFiles
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** From a receipt to its [Reading]: Claude reads it when there is a key, and our own reader whenever Claude does not. */
class Readings(
    private val store: Store,
    private val files: ReceiptFiles,
    private val own: OwnReader,
    private val claude: ClaudeReader?,
    private val clock: Clock,
) : AutoCloseable {
    /** One picture at a time: that is what a server with 512 MB has room for. */
    private val oneAtATime = Mutex()

    /** Null when there is nothing to read any more: the file has gone. */
    suspend fun read(turn: Turn): Reading? {
        val began = TimeSource.Monotonic.markNow()
        val row =
            store.read { ReceiptTable.selectAll().where { ReceiptTable.id eq turn.receiptId }.singleOrNull() } ?: return null
        val type = FileType.entries.first { it.mediaType == row[ReceiptTable.mediaType] }
        val bytes = files.toRead(row) ?: return null
        val hints = store.read { hints(turn.ownerId) }

        val first = claude?.read(type, bytes, hints)
        val (fields, engine) =
            when (first) {
                is ClaudeReader.Outcome.Read -> {
                    first.fields to ReadingEngine.claude
                }

                else -> {
                    val result = oneAtATime.withLock { withContext(Dispatchers.Default) { own.read(type, bytes, hints) } }
                    result.fields to if (result.fromText) ReadingEngine.pdf_text else ReadingEngine.ocr
                }
            }
        val category =
            store.read {
                suggestCategory(turn.ownerId, turn.worldId, fields.merchant?.value, fields.lines.map { it.text })
            }
        val fallback = (first as? ClaudeReader.Outcome.Fallback)?.why
        return readingOf(fields, engine, fallback, category, began.elapsedNow().inWholeMilliseconds.toInt())
    }

    /**
     * The first picture takes several times as long as every other one: Tesseract and its models have to be loaded, and Java has never run
     * the code. So the server reads a sample for itself before somebody waits for it. With Claude in front our own reader is only the reserve.
     */
    suspend fun warmUp() {
        if (claude != null) return
        val today = Dubai.today(clock)
        val sample = files.sample(SampleId.client_lunch, today)
        oneAtATime.withLock { withContext(Dispatchers.Default) { own.read(sample.type, sample.large, ReaderHints(today)) } }
    }

    override fun close() {
        claude?.close()
    }

    private fun JdbcTransaction.hints(ownerId: Uuid): ReaderHints {
        val company = CompanyTable.selectAll().first()
        val latest = ExpenseTable.spentOn.max()
        val known =
            ExpenseTable
                .select(ExpenseTable.merchant, ExpenseTable.invoiceTrn, latest)
                .where { ExpenseTable.ownerId eq ownerId }
                .groupBy(ExpenseTable.merchant, ExpenseTable.invoiceTrn)
                .orderBy(latest, SortOrder.DESC)
                .limit(MOST_KNOWN)
                .map { KnownMerchant(it[ExpenseTable.merchant], it[ExpenseTable.invoiceTrn].ifBlank { null }) }
        return ReaderHints(
            today = Dubai.today(clock),
            ownNames = listOf(company[CompanyTable.name], company[CompanyTable.nameAr]),
            ownTrn = company[CompanyTable.trn],
            knownMerchants = known,
        )
    }

    companion object {
        private const val MOST_KNOWN = 200

        fun readingOf(
            fields: ReceiptFields,
            engine: ReadingEngine,
            fallback: ReadingFallback?,
            category: CategorySuggestion?,
            tookMs: Int,
        ): Reading {
            fun text(found: Found<String>?) = found?.let { ReadText(it.value, it.confidence, it.sure) }
            return Reading(
                engine = engine,
                fallback = fallback,
                outcome = ReadingOutcome.valueOf(fields.outcome.name),
                tookMs = tookMs,
                merchant = text(fields.merchant),
                spentOn = fields.spentOn?.let { ReadDay(it.value, it.confidence, it.sure) },
                total = fields.total?.let { ReadMoney(it.value, it.confidence, it.sure) },
                vat = fields.vat?.let { ReadMoney(it.value, it.confidence, it.sure) },
                trn = text(fields.trn),
                invoiceNumber = text(fields.invoiceNumber),
                invoiceKind = fields.invoiceKind,
                paidInCash = fields.paidInCash,
                lines = fields.lines.map { ReadLine(it.text, it.quantity, it.total) },
                category = category,
            )
        }
    }
}
