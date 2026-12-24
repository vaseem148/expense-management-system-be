package masroof.service.drawing

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PaidHow
import masroof.core.receipt.Paper
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedCustomer
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedMerchant
import masroof.core.receipt.PrintedPayment
import masroof.core.receipt.PrintedReceipt
import masroof.service.files.FileType
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper

class ReceiptArtistTest :
    StringSpec({
        val karak =
            PrintedReceipt(
                merchant =
                    PrintedMerchant(
                        "Karak House",
                        "كرك هاوس",
                        "Al Rigga Road, Deira, Dubai",
                        "شارع الرقة، ديرة، دبي",
                        "100345678900003",
                        "+971 4 555 0142",
                    ),
                day = LocalDate(2026, 12, 23),
                time = LocalTime(16, 5),
                number = "004512",
                lines =
                    listOf(
                        PrintedLine("Karak tea", 600, "شاي كرك", 2),
                        PrintedLine("Chicken paratha", 1200, "براتا دجاج"),
                    ),
                net = 1714,
                vat = 86,
                total = 1800,
                payment = PrintedPayment(PaidHow.cash, given = 2000),
                language = PaperLanguage.both,
            )
        val laptop =
            PrintedReceipt(
                merchant =
                    PrintedMerchant(
                        "Gulf Circuit Trading LLC",
                        "جلف سيركت للتجارة ذ.م.م",
                        "Khalid Bin Al Waleed Road, Bur Dubai, Dubai",
                        "شارع خالد بن الوليد، بر دبي، دبي",
                        "100412233400003",
                        "+971 4 555 0177",
                    ),
                day = LocalDate(2026, 12, 21),
                number = "GCT-2026-1187",
                kind = InvoiceKind.full,
                lines =
                    listOf(
                        PrintedLine("Laptop 14 inch, 32 GB", 899000, "حاسوب محمول 14 بوصة"),
                        PrintedLine("USB-C dock", 65000, "قاعدة توصيل"),
                    ),
                net = 964000,
                vat = 48200,
                total = 1012200,
                payment = PrintedPayment(PaidHow.transfer),
                customer = PrintedCustomer("Seventh Dune Consulting", "Al Sufouh, Dubai", "100598877600003"),
                language = PaperLanguage.both,
                paper = Paper.page,
            )

        "the same data is the same file" {
            for (type in FileType.entries) {
                ReceiptArtist.draw(karak, type) contentEquals ReceiptArtist.draw(karak.copy(), type) shouldBe true
                ReceiptArtist.draw(laptop, type) contentEquals ReceiptArtist.draw(laptop.copy(), type) shouldBe true
            }
        }

        "every picture has the size that is promised without drawing it" {
            for (receipt in listOf(karak, laptop)) {
                val picture = ReceiptArtist.picture(receipt)
                picture.width shouldBe ReceiptArtist.WIDTH
                picture.height shouldBe ReceiptArtist.heightOf(receipt.paper)
            }
        }

        "the text of a drawn PDF can be read again, Arabic too" {
            val text = Loader.loadPDF(ReceiptArtist.draw(laptop, FileType.PDF)).use { PDFTextStripper().getText(it) }
            for (word in listOf(
                "Gulf Circuit Trading LLC",
                "GCT-2026-1187",
                "100412233400003",
                "10,122.00",
                "Seventh Dune Consulting",
            )) {
                text shouldContain word
            }
            for (word in listOf("فاتورة ضريبية", "حاسوب محمول", "قاعدة توصيل")) text shouldContain word
        }

        "every receipt says that it is none" {
            val text = Loader.loadPDF(ReceiptArtist.draw(karak, FileType.PDF)).use { PDFTextStripper().getText(it) }
            text shouldContain "Sample. Not a real receipt."
        }
    })
