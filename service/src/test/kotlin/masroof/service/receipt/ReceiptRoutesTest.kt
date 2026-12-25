package masroof.service.receipt

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import kotlinx.datetime.LocalDate
import masroof.core.expense.Role
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.receipt.InvoiceKind
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.again
import masroof.service.api.DuplicateReceipt
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.ReadingEngine
import masroof.service.api.ReadingOutcome
import masroof.service.api.ReadingState
import masroof.service.api.Receipt
import masroof.service.api.SampleId
import masroof.service.api.SampleRequest
import masroof.service.db.ReceiptTable
import masroof.service.db.Store
import masroof.service.drawing.ReceiptArtist
import masroof.service.files.FilePart
import masroof.service.files.FileStore
import masroof.service.files.FileType
import masroof.service.files.ReceiptFile
import masroof.service.reading.ReadingDesk
import masroof.service.service
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ReceiptRoutesTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }
        val today = LocalDate(2026, 12, 24)
        val photo = ReceiptArtist.draw(Samples.receipt(SampleId.taxi, today), FileType.JPEG)

        fun form(
            id: Uuid,
            file: ByteArray?,
            capturedAt: String = "2026-12-24T07:59:00Z",
            extra: String? = null,
        ) = MultiPartFormDataContent(
            formData {
                append("id", id.toString())
                append("capturedAt", capturedAt)
                extra?.let { append(it, "x") }
                file?.let {
                    val headers = Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"photo.jpg\"") }
                    append("file", it, headers)
                }
            },
        )

        "a sample is drawn, stored, read and shown" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                val sent = karim.post("/receipts/sample", SampleRequest(id, SampleId.hotel))
                sent.status shouldBe 202
                sent.body<Receipt>().run {
                    state shouldBe ReadingState.waiting
                    sample shouldBe SampleId.hotel
                    width shouldBe ReceiptArtist.WIDTH
                    reading shouldBe null
                }

                koin.get<ReadingDesk>().readNext() shouldBe true
                koin.get<ReadingDesk>().readNext() shouldBe false

                val receipt = karim.get("/receipts/$id").body<Receipt>()
                receipt.state shouldBe ReadingState.done
                receipt.reading.shouldNotBeNull().run {
                    engine shouldBe ReadingEngine.ocr
                    fallback shouldBe null
                    outcome shouldBe ReadingOutcome.complete
                    merchant?.value shouldBe "Creekside Suites"
                    spentOn?.value shouldBe LocalDate(2026, 12, 17)
                    total?.value shouldBe Money(189000, Currency.AED)
                    vat?.value shouldBe Money(9000, Currency.AED)
                    trn?.value shouldBe "100518273600003"
                    invoiceNumber?.value shouldBe "CS-20418"
                    invoiceKind shouldBe InvoiceKind.simplified
                    paidInCash shouldBe false
                    lines.map { it.text to it.quantity } shouldBe listOf("Deluxe room" to 2)
                    category?.categoryId shouldBe Uuid.parse("01a2a7ec-2200-7000-8000-000000000303")
                }
            }
        }

        "a photo is made ready, kept in three sizes, and nobody has to load it twice" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                karim.post("/receipts", form(id, photo)).status shouldBe 202

                val small = karim.get("/receipts/$id/file?size=small")
                small.headers[HttpHeaders.ContentType] shouldBe "image/jpeg"
                small.headers[HttpHeaders.CacheControl] shouldContain "private, max-age=86400"
                ImageIO.read(ByteArrayInputStream(small.bytes)).width shouldBe 480
                ImageIO.read(ByteArrayInputStream(karim.get("/receipts/$id/file").bytes)).width shouldBe ReceiptArtist.WIDTH
                karim.get("/receipts/$id/file?size=original").headers[HttpHeaders.ContentType] shouldBe "image/jpeg"
                val tag = small.headers[HttpHeaders.ETag].shouldNotBeNull()
                karim.get("/receipts/$id/file?size=small", mapOf(HttpHeaders.IfNoneMatch to tag)).status shouldBe 304

                // The answer was lost, so the phone sends it again.
                karim.post("/receipts", form(id, photo)).status shouldBe 200
                receiptsOf(store, karim) shouldBe 1
            }
        }

        "a PDF keeps its text, and its first page is a picture" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                val pdf = ReceiptArtist.draw(Samples.receipt(SampleId.laptop_full, today), FileType.PDF)
                karim.post("/receipts", form(id, pdf)).body<Receipt>().mediaType shouldBe "application/pdf"
                karim.get("/receipts/$id/file?size=original").bytes.decodeToString(0, 5) shouldBe "%PDF-"
                ImageIO.read(ByteArrayInputStream(karim.get("/receipts/$id/file?size=small").bytes)).width shouldBe 480
                while (koin.get<ReadingDesk>().readNext()) Unit
                karim.get("/receipts/$id").body<Receipt>().reading.shouldNotBeNull().run {
                    engine shouldBe ReadingEngine.pdf_text
                    outcome shouldBe ReadingOutcome.complete
                    total?.value shouldBe Money(1012200, Currency.AED)
                    invoiceKind shouldBe InvoiceKind.full
                }
            }
        }

        "what is no receipt is refused with its reason, and leaves nothing behind" {
            service(store) {
                val karim = visitor(Role.employee)

                suspend fun refused(file: ByteArray?) = karim.post("/receipts", form(Uuid.random(), file))
                refused("just a text".encodeToByteArray()).run {
                    status shouldBe 415
                    problem.code shouldBe ProblemCode.wrong_media
                }
                refused(photo.copyOf(photo.size / 2)).run {
                    status shouldBe 422
                    problem.code shouldBe ProblemCode.unreadable_file
                }
                refused(pages(6)).problem.run {
                    code shouldBe ProblemCode.unreadable_file
                    details?.limit shouldBe 5
                }
                refused(photo + ByteArray(ReceiptFile.MOST_BYTES)).run {
                    status shouldBe 413
                    problem.details?.limit shouldBe ReceiptFile.MOST_BYTES.toLong()
                }
                refused(null).problem.errors?.map { it.field to it.code } shouldBe listOf("file" to FieldProblemCode.required)
                karim.post("/receipts", form(Uuid.random(), photo, capturedAt = "yesterday", extra = "note")).problem.run {
                    code shouldBe ProblemCode.invalid
                    errors?.map { it.field to it.code }.orEmpty() shouldContainExactlyInAnyOrder
                        listOf("note" to FieldProblemCode.unknown, "capturedAt" to FieldProblemCode.format)
                }
                karim.post("/receipts", "{}").problem.code shouldBe ProblemCode.wrong_media
                receiptsOf(store, karim) shouldBe 0
                koin.get<FileStore>().writtenBefore(Instant.DISTANT_FUTURE).size shouldBe filesInUse(store)
            }
        }

        "the key of a request makes it happen once" {
            service(store) {
                val karim = visitor(Role.employee)
                val key = Uuid.random()
                val id = Uuid.random()
                val first = karim.post("/receipts/sample", SampleRequest(id, SampleId.karak), key)
                karim.post("/receipts/sample", SampleRequest(Uuid.random(), SampleId.karak), key).problem.code shouldBe
                    ProblemCode.key_reused
                first.status shouldBe 202
                receiptsOf(store, karim) shouldBe 1
                koin.get<FileStore>().writtenBefore(Instant.DISTANT_FUTURE).size shouldBe filesInUse(store)
            }
        }

        "a receipt belongs to one person" {
            service(store) {
                val karim = visitor(Role.employee)
                val manager = karim.colleague(Role.manager)
                val stranger = visitor(Role.finance)
                val id = Uuid.random()
                karim.post("/receipts/sample", SampleRequest(id, SampleId.karak))

                // Not handed in yet: nobody else knows that it exists.
                for (other in listOf(manager, stranger)) {
                    other.get("/receipts/$id").problem.code shouldBe ProblemCode.not_found
                    other.get("/receipts/$id/file").problem.code shouldBe ProblemCode.not_found
                    other.delete("/receipts/$id").problem.code shouldBe ProblemCode.not_found
                }
                manager
                    .post("/receipts", form(id, photo))
                    .problem.errors
                    ?.single()
                    ?.field shouldBe "id"

                handIn(store, karim, receiptId = id)
                manager.get("/receipts/$id").body<Receipt>().expenseId shouldNotBe null
                manager.get("/receipts/$id/file?size=small").status shouldBe 200
                manager.delete("/receipts/$id").problem.code shouldBe ProblemCode.forbidden
                manager.post("/receipts/$id/read", "").problem.code shouldBe ProblemCode.forbidden
                stranger.get("/receipts/$id").problem.code shouldBe ProblemCode.not_found
                karim.delete("/receipts/$id").problem.code shouldBe ProblemCode.receipt_in_use
                nobody.get("/receipts/$id").problem.code shouldBe ProblemCode.signed_out
            }
        }

        "a receipt that is thrown away is gone with its files" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                karim.post("/receipts/sample", SampleRequest(id, SampleId.karak))
                val key =
                    store.read {
                        ReceiptTable.select(ReceiptTable.fileKey).where { ReceiptTable.id eq id }.single()[ReceiptTable.fileKey]!!
                    }
                karim.delete("/receipts/$id").status shouldBe 204
                karim.get("/receipts/$id").status shouldBe 404
                (key in koin.get<FileStore>().writtenBefore(Instant.DISTANT_FUTURE)) shouldBe false
            }
        }

        "the same receipt a second time is noticed before it is read" {
            service(store) {
                val karim = visitor(Role.employee)
                val first = Uuid.random()
                val second = Uuid.random()
                karim.post("/receipts/sample", SampleRequest(first, SampleId.karak)).body<Receipt>().duplicateOf shouldBe null
                clock.advance(1.minutes)
                karim.post("/receipts/sample", SampleRequest(second, SampleId.karak)).body<Receipt>().duplicateOf shouldBe
                    DuplicateReceipt(first, null)
                karim.get("/receipts/$first").body<Receipt>().duplicateOf shouldBe null
                karim.post("/receipts/sample", SampleRequest(Uuid.random(), SampleId.taxi)).body<Receipt>().duplicateOf shouldBe
                    null
            }
        }

        "a receipt can be read again" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                karim.post("/receipts/sample", SampleRequest(id, SampleId.karak))
                val desk = koin.get<ReadingDesk>()
                while (desk.readNext()) Unit
                val before = karim.get("/receipts/$id").body<Receipt>()
                before.state shouldBe ReadingState.done
                karim.post("/receipts/$id/read", "").run {
                    status shouldBe 202
                    body<Receipt>().state shouldBe ReadingState.waiting
                }
                // It waits already: nothing changes.
                karim.post("/receipts/$id/read", "").body<Receipt>().state shouldBe ReadingState.waiting
                desk.readNext() shouldBe true
                karim
                    .get("/receipts/$id")
                    .body<Receipt>()
                    .reading
                    ?.merchant shouldBe before.reading?.merchant
            }
        }

        "sixty readings in a day are enough for a visitor, and reading again is one of them" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                karim.post("/receipts/sample", SampleRequest(id, SampleId.karak)).status shouldBe 202
                repeat(59) { karim.post("/receipts/$id/read", "").status shouldBe 202 }
                karim.post("/receipts/$id/read", "").problem.code shouldBe ProblemCode.too_many_requests
                karim.post("/receipts/sample", SampleRequest(Uuid.random(), SampleId.taxi)).problem.code shouldBe
                    ProblemCode.too_many_requests
            }
        }

        "receipts of the shared company are drawn when somebody looks" {
            service(store) {
                val finance = visitor(Role.finance)
                val id = Uuid.random()
                store.write { companyReceipt(id, today) }
                val large = ImageIO.read(ByteArrayInputStream(finance.get("/receipts/$id/file").bytes))
                large.width shouldBe ReceiptArtist.WIDTH
                finance.get("/receipts/$id/file?size=small").bytes.size shouldBeLessThan 80_000
                finance.delete("/receipts/$id").problem.code shouldBe ProblemCode.demo_shared
                visitor(Role.employee).get("/receipts/$id").problem.code shouldBe ProblemCode.not_found
            }
        }

        "everybody can look at the samples before they come in" {
            service(store) {
                for (sample in SampleId.entries) {
                    val picture = nobody.get("/samples/${sample.wire}/picture")
                    picture.status shouldBe 200
                    ImageIO.read(ByteArrayInputStream(picture.bytes)).width shouldBe 480
                }
                nobody.get("/samples/diamonds/picture").status shouldBe 422
            }
        }

        "files that nobody knows are swept away, the others stay" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = Uuid.random()
                karim.post("/receipts", form(id, photo))
                val files = koin.get<FileStore>()
                files.put("0000-lost", mapOf(FilePart.small to byteArrayOf(1)))
                clock.advance(2.hours)
                koin.get<ReceiptDoor>().sweep()
                files.get("0000-lost", FilePart.small) shouldBe null
                karim.again().get("/receipts/$id/file").status shouldBe 200
            }
        }
    })

private fun pages(count: Int): ByteArray =
    PDDocument().use { document ->
        repeat(count) { document.addPage(PDPage()) }
        ByteArrayOutputStream().also(document::save).toByteArray()
    }

private suspend fun receiptsOf(
    store: Store,
    person: Visitor,
): Int = store.read { ReceiptTable.selectAll().where { ReceiptTable.ownerId eq person.id }.count() }.toInt()

/** The number of receipts with files. More files than that would be leftovers. */
private suspend fun filesInUse(store: Store): Int =
    store.read { ReceiptTable.selectAll().where { ReceiptTable.drawing.isNull() }.count() }.toInt()
