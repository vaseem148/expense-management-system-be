package masroof.service.receipt

import io.ktor.http.ContentType
import masroof.core.calendar.Dubai
import masroof.service.Config
import masroof.service.Part
import masroof.service.StorageKind
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.SampleId
import masroof.service.api.SampleRequest
import masroof.service.db.ReceiptTable
import masroof.service.db.Store
import masroof.service.expense.Sight
import masroof.service.files.DatabaseFiles
import masroof.service.files.FilePart
import masroof.service.files.FileStore
import masroof.service.files.FileType
import masroof.service.files.FolderFiles
import masroof.service.files.ReceiptFile
import masroof.service.files.RefusedFile
import masroof.service.http.Answer
import masroof.service.http.Limits
import masroof.service.http.Request
import masroof.service.http.accepted
import masroof.service.http.nothing
import masroof.service.http.ok
import masroof.service.http.refuse
import masroof.service.reading.Claude
import masroof.service.reading.ClaudeReader
import masroof.service.reading.Ocr
import masroof.service.reading.OwnReader
import masroof.service.reading.ReadingDesk
import masroof.service.reading.Readings
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.select
import org.koin.dsl.module
import org.koin.dsl.onClose
import java.nio.file.Path
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Pictures and PDFs: they come in, they are read, and they are shown again. */
val receiptPart =
    Part(
        module =
            module {
                single<FileStore> {
                    val config = get<Config>()
                    when (config.storage) {
                        StorageKind.DATABASE -> DatabaseFiles(get(), get())
                        StorageKind.FOLDER -> FolderFiles(Path.of(config.storageFolder, "receipts"))
                    }
                }
                single { ReceiptFiles(get()) }
                single { Receipts(get()) }
                single { Ocr() } onClose { it?.close() }
                single { OwnReader(get()) }
                single {
                    val config = get<Config>()
                    val claude =
                        getOrNull<ClaudeReader>()
                            ?: config.anthropicKey?.let {
                                Claude(
                                    Claude.client(it),
                                    config.claudeModel,
                                    config.claudeDailyReads,
                                    get(),
                                )
                            }
                    Readings(get(), get(), get(), claude, get())
                } onClose { it?.close() }
                single { ReadingDesk(get(), get(), get()) }
                single { ReceiptDoor(get(), get(), get(), get(), get(), get(), get()) }
            },
        operations = { koin ->
            val door = koin.get<ReceiptDoor>()
            on("uploadReceipt") { door.upload(this) }
            on("takeSampleReceipt") { door.takeSample(this) }
            on("getReceipt") { door.show(this) }
            on("deleteReceipt") { door.delete(this) }
            on("readReceiptAgain") { door.readAgain(this) }
            on("getReceiptFile") { door.file(this) }
            on("getSamplePicture") { door.samplePicture(this) }
        },
        jobs = { koin ->
            regularly("receipt_leftovers", every = 12.hours) { koin.get<ReceiptDoor>().sweep() }
        },
        background = { koin -> koin.get<ReadingDesk>().run() },
    )

/** The operations of /receipts and /samples: files outside of the transactions, rows inside. */
class ReceiptDoor(
    private val store: Store,
    private val files: FileStore,
    private val pictures: ReceiptFiles,
    private val receipts: Receipts,
    private val desk: ReadingDesk,
    private val limits: Limits,
    private val clock: Clock,
) {
    suspend fun upload(request: Request): Answer =
        with(request) {
            countReading()
            val upload = Upload.of(call)
            val me = sight()
            // Sent again, because the answer was lost on the way: nothing has to be looked at a second time.
            store.read { receipts.known(this, me, upload.id) }?.let { return ok(it) }
            val file =
                try {
                    pictures.check(upload.file)
                } catch (refused: RefusedFile) {
                    refuse(ProblemCode.valueOf(refused.code.name), refused.limit?.let { ProblemDetails(limit = it) })
                }
            add(request, me, upload.id, upload.capturedAt, file, sample = null, sameAs = upload.fingerprint())
        }

    suspend fun takeSample(request: Request): Answer =
        with(request) {
            countReading()
            val wanted = body<SampleRequest>()
            val me = sight()
            store.read { receipts.known(this, me, wanted.id) }?.let { return ok(it) }
            val file = pictures.sample(wanted.sample, Dubai.today(clock))
            add(
                request,
                me,
                wanted.id,
                clock.now(),
                file,
                wanted.sample,
                sameAs = "${wanted.id} ${wanted.sample}".encodeToByteArray(),
            )
        }

    private suspend fun add(
        request: Request,
        me: Sight,
        id: Uuid,
        capturedAt: Instant,
        file: ReceiptFile,
        sample: SampleId?,
        sameAs: ByteArray,
    ): Answer {
        val key = Uuid.random().toString()
        val parts = mutableMapOf(FilePart.small to file.small, FilePart.large to file.large)
        file.pdf?.let { parts[FilePart.original] = it }
        files.put(key, parts)
        var used = false
        try {
            val answer =
                request.once(of = sameAs) {
                    val added = receipts.add(this, me, id, capturedAt, StoredReceipt(file, key, sample))
                    used = added.isNew
                    if (added.isNew) accepted(added.receipt) else ok(added.receipt)
                }
            if (used) desk.wake()
            return answer
        } catch (trouble: Throwable) {
            // The transaction was undone, so nothing points to these files.
            used = false
            throw trouble
        } finally {
            if (!used) files.delete(listOf(key))
        }
    }

    suspend fun show(request: Request): Answer = with(request) { ok(store.read { receipts.get(this, sight(), pathId) }) }

    suspend fun delete(request: Request): Answer {
        val key = store.write { receipts.delete(this, request.sight(), request.pathId) }
        files.delete(listOfNotNull(key))
        return nothing()
    }

    suspend fun readAgain(request: Request): Answer {
        request.countReading()
        val answer = request.once { accepted(receipts.readAgain(this, request.sight(), request.pathId)) }
        desk.wake()
        return answer
    }

    suspend fun file(request: Request): Answer {
        val row = store.read { receipts.visible(this, request.sight(), request.pathId) }
        val part = request.choice<FilePart>("size") ?: FilePart.large
        val content = pictures.content(row, part) ?: refuse(ProblemCode.not_found)
        return Answer.File(content.bytes, content.type.contentType, keepFor = 1.days)
    }

    suspend fun samplePicture(request: Request): Answer {
        val sample = checkNotNull(SampleId.of(request.path("sample")))
        return Answer.File(pictures.sample(sample, Dubai.today(clock)).small, ContentType.Image.JPEG, keepFor = 7.days)
    }

    /** Files whose row was never written, or that stayed when their row was deleted. */
    suspend fun sweep() {
        for (keys in files.writtenBefore(clock.now() - 1.hours).chunked(500)) {
            val used =
                store.read {
                    ReceiptTable
                        .select(ReceiptTable.fileKey)
                        .where { ReceiptTable.fileKey inList keys }
                        .mapNotNull { it[ReceiptTable.fileKey] }
                        .toSet()
                }
            files.delete(keys - used)
        }
    }

    private val FileType.contentType: ContentType get() = ContentType.parse(mediaType)

    private fun Request.sight() = Sight(caller.id, caller.worldId, caller.role)

    /** Nothing here is as much work as reading, and everybody waits in the same queue. So a second reading counts like a new receipt. */
    private suspend fun Request.countReading() =
        limits.count(
            "receipts ${caller.id}",
            most = if (caller.isVisitor) MOST_OF_A_VISITOR else MOST_OF_A_PERSON,
            every = 1.days,
        )

    private companion object {
        /** A visitor tries things out; nobody has more receipts than this in a day. */
        const val MOST_OF_A_VISITOR = 60
        const val MOST_OF_A_PERSON = 400
    }
}
