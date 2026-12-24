package masroof.service.receipt

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import masroof.core.receipt.PrintedReceipt
import masroof.service.api.SampleId
import masroof.service.db.ReceiptTable
import masroof.service.drawing.ReceiptArtist
import masroof.service.files.FilePart
import masroof.service.files.FileStore
import masroof.service.files.FileType
import masroof.service.files.Pictures
import masroof.service.files.ReceiptFile
import org.jetbrains.exposed.v1.core.ResultRow
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

/**
 * Gives the picture of a receipt, wherever it comes from: a stored file, or a drawing. The receipts of the demo company are only kept as
 * data, and drawn when somebody looks at them; a thousand of them need no room that way.
 */
class ReceiptFiles(
    private val store: FileStore,
) {
    /** Pictures take memory while they are made, and the server has little of it. */
    private val studio = Semaphore(1)
    private val drawn = Recent<Pair<Uuid, FilePart>, ByteArray>(MOST_DRAWN)
    private val samples = ConcurrentHashMap<SampleId, Pair<LocalDate, ReceiptFile>>()

    class Content(
        val bytes: ByteArray,
        val type: FileType,
    )

    /** Null when the file has gone. */
    suspend fun content(
        receipt: ResultRow,
        part: FilePart,
    ): Content? {
        val isPdf = receipt[ReceiptTable.mediaType] == FileType.PDF.mediaType
        // What was sent as a picture is kept in one size only, so its original is the large one.
        val wanted = if (part == FilePart.original && !isPdf) FilePart.large else part
        val type = if (wanted == FilePart.original) FileType.PDF else FileType.JPEG
        val drawing = receipt[ReceiptTable.drawing]
        val bytes =
            if (drawing == null) {
                receipt[ReceiptTable.fileKey]?.let { store.get(it, wanted) }
            } else {
                val key = receipt[ReceiptTable.id] to wanted
                drawn.get(key) ?: draw(drawing, wanted).also { drawn.put(key, it) }
            }
        return bytes?.let { Content(it, type) }
    }

    /** What the readers get: a PDF as it is, a picture in its large size. */
    suspend fun toRead(receipt: ResultRow): ByteArray? = content(receipt, FilePart.original)?.bytes

    private suspend fun draw(
        drawing: PrintedReceipt,
        part: FilePart,
    ): ByteArray =
        inStudio {
            when (part) {
                FilePart.original -> ReceiptArtist.draw(drawing, FileType.PDF)

                FilePart.large -> ReceiptArtist.draw(drawing, FileType.JPEG)

                // Drawn small from the beginning: most lists show many of these.
                FilePart.small -> ReceiptArtist.draw(drawing, FileType.JPEG, Pictures.SMALL_WIDTH)
            }
        }

    /** A sample, drawn like a photo and checked like an upload. It changes once a day, with the days on it. */
    suspend fun sample(
        id: SampleId,
        today: LocalDate,
    ): ReceiptFile {
        samples[id]?.takeIf { it.first == today }?.let { return it.second }
        val file = inStudio { ReceiptFile.of(ReceiptArtist.draw(Samples.receipt(id, today), Samples.typeOf(id))) }
        samples[id] = today to file
        return file
    }

    /** Checks what somebody sent. Refuses with a [masroof.service.files.RefusedFile]. */
    suspend fun check(bytes: ByteArray): ReceiptFile = inStudio { ReceiptFile.of(bytes) }

    private suspend fun <T> inStudio(work: () -> T): T = studio.withPermit { withContext(Dispatchers.Default) { work() } }

    private companion object {
        /** About 30 KB each when they are small. */
        const val MOST_DRAWN = 60
    }
}

/** Keeps the last few and forgets the rest. */
private class Recent<K, V>(
    private val most: Int,
) {
    private val kept =
        object : LinkedHashMap<K, V>(most, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<K, V>): Boolean = size > most
        }

    @Synchronized
    fun get(key: K): V? = kept[key]

    @Synchronized
    fun put(
        key: K,
        value: V,
    ) {
        kept[key] = value
    }
}
