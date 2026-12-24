package masroof.service.reading

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.ReaderHints
import masroof.core.receipt.ReadingOutcome
import masroof.service.api.Reading
import masroof.service.api.ReadingEngine
import masroof.service.api.SampleId
import masroof.service.drawing.ReceiptArtist
import masroof.service.files.FileType
import masroof.service.files.ReceiptFile
import masroof.service.receipt.Samples
import java.awt.image.BufferedImage

/** Here the recogniser really runs. */
class OwnReaderTest :
    StringSpec({
        val today = LocalDate(2026, 12, 24)
        val ocr = Ocr()
        afterSpec { ocr.close() }
        val reader = OwnReader(ocr)
        val hints = ReaderHints(today, listOf("Seventh Dune Consulting", "الكثيب السابع للاستشارات"), "100482917300003")

        /** As it goes through the server: drawn, checked, made smaller, compressed again. */
        fun read(sample: SampleId): OwnReader.Result {
            val file = ReceiptFile.of(ReceiptArtist.draw(Samples.receipt(sample, today), Samples.typeOf(sample)))
            return reader.read(file.type, file.pdf ?: file.large, hints)
        }

        "every sample is read without a mistake in what it says about money, day and shop" {
            for (sample in SampleId.entries) {
                val printed = Samples.receipt(sample, today)
                val fields = read(sample).fields
                val currency = Currency.of(printed.currency)!!
                val name = if (sample == SampleId.stationery_ar) printed.merchant.nameAr else printed.merchant.name
                listOf<Any?>(
                    sample,
                    fields.merchant?.value,
                    fields.spentOn?.value,
                    fields.total?.value,
                    fields.vat?.value,
                    fields.trn?.value,
                    fields.invoiceNumber?.value,
                    fields.invoiceKind,
                ) shouldBe
                    listOf(
                        sample,
                        name,
                        printed.day,
                        Money(printed.total, currency),
                        printed.vat?.let { Money(it, currency) },
                        printed.merchant.trn,
                        printed.number,
                        printed.kind,
                    )
            }
        }

        "the first receipt of a visitor needs no correction" {
            read(SampleId.karak).fields.outcome shouldBe ReadingOutcome.complete
            read(SampleId.client_lunch).fields.outcome shouldBe ReadingOutcome.complete
        }

        "a picture of nothing has no fields" {
            val picture = BufferedImage(600, 800, BufferedImage.TYPE_3BYTE_BGR)
            val file =
                ReceiptFile.of(
                    masroof.service.files.Pictures
                        .png(picture),
                )
            reader.read(FileType.JPEG, file.large, hints).fields.outcome shouldBe ReadingOutcome.nothing
        }

        "a photo that lies on its side is turned" {
            val upright = ReceiptArtist.picture(Samples.receipt(SampleId.karak, today))
            val turned = BufferedImage(upright.height, upright.width, BufferedImage.TYPE_3BYTE_BGR)
            for (y in 0 until upright.height) {
                for (x in 0 until upright.width) {
                    turned.setRGB(
                        upright.height - 1 - y,
                        x,
                        upright.getRGB(x, y),
                    )
                }
            }
            val file =
                ReceiptFile.of(
                    masroof.service.files.Pictures
                        .jpeg(turned),
                )
            reader
                .read(FileType.JPEG, file.large, hints)
                .fields.total
                .shouldNotBeNull()
                .value shouldBe Money(1800, Currency.AED)
        }

        "usual photos of receipts that nobody has tuned for" {
            val measurement = ReaderMeasurement(reader)
            for (seed in 9_001..9_012) measurement.photo(seed, level = 1)
            for (seed in 9_101..9_104) measurement.pdf(seed)
            measurement.fields.getValue("total").share shouldBeGreaterThanOrEqual 0.7
            measurement.fields.getValue("day").share shouldBeGreaterThanOrEqual 0.7
            measurement.fields.getValue("merchant").share shouldBeGreaterThanOrEqual 0.6
            measurement.fields.values.sumOf(FieldScore::wrongButSure) shouldBeLessThanOrEqual 2
        }
    })

internal fun readingOfNothing(): Reading =
    Readings.readingOf(
        masroof.core.receipt.ReceiptFields(invoiceKind = InvoiceKind.none),
        ReadingEngine.ocr,
        null,
        null,
        tookMs = 1,
    )
