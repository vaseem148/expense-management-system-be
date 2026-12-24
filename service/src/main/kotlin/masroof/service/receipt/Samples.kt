package masroof.service.receipt

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import masroof.core.calendar.Holidays
import masroof.core.calendar.UaeHolidays
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PaidHow
import masroof.core.receipt.Paper
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedCustomer
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedMerchant
import masroof.core.receipt.PrintedPayment
import masroof.core.receipt.PrintedReceipt
import masroof.service.api.SampleId
import masroof.service.files.FileType

/**
 * Eight receipts for somebody who has none at hand. Each shows something else that the program can do. They are drawn and then really read;
 * nothing in the reader knows them. Their days move with today and are never on a weekend, so the rules find only what they shall find.
 */
object Samples {
    private val holidays = Holidays(UaeHolidays.list)

    fun typeOf(id: SampleId): FileType =
        when (id) {
            SampleId.cloud_usd, SampleId.laptop_full -> FileType.PDF
            else -> FileType.JPEG
        }

    fun receipt(
        id: SampleId,
        today: LocalDate,
    ): PrintedReceipt =
        when (id) {
            SampleId.karak -> karak(today)
            SampleId.client_lunch -> clientLunch(today)
            SampleId.hotel -> hotel(today)
            SampleId.taxi -> taxi(today)
            SampleId.stationery_ar -> stationery(today)
            SampleId.cloud_usd -> cloud(today)
            SampleId.wrong_vat -> wrongVat(today)
            SampleId.laptop_full -> laptop(today)
        }

    /** So many days ago, or the last working day before that. */
    private fun LocalDate.daysAgo(days: Int): LocalDate {
        var day = minus(days, DateTimeUnit.DAY)
        while (holidays.isClosed(day)) day = day.minus(1, DateTimeUnit.DAY)
        return day
    }

    private fun karak(today: LocalDate) =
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
            day = today.daysAgo(1),
            time = LocalTime(16, 5),
            number = "004512",
            lines = listOf(PrintedLine("Karak tea", 600, "شاي كرك", 2), PrintedLine("Chicken paratha", 1200, "براتا دجاج")),
            net = 1714,
            vat = 86,
            total = 1800,
            payment = PrintedPayment(PaidHow.cash, given = 2000),
            language = PaperLanguage.both,
        )

    private fun clientLunch(today: LocalDate) =
        PrintedReceipt(
            merchant =
                PrintedMerchant(
                    "Saffron Table Restaurant",
                    "مطعم مائدة الزعفران",
                    "Al Wasl Road, Jumeirah, Dubai",
                    "شارع الوصل، جميرا، دبي",
                    "100287451900003",
                    "+971 4 555 0118",
                ),
            day = today.daysAgo(2),
            time = LocalTime(13, 48),
            number = "ST-88142",
            lines =
                listOf(
                    PrintedLine("Mixed grill platter", 19000, "مشاوي مشكلة", 2),
                    PrintedLine("Grilled hammour", 12000, "هامور مشوي"),
                    PrintedLine("Fattoush salad", 5600, "سلطة فتوش", 2),
                    PrintedLine("Fresh lemon mint", 6600, "ليمون بالنعناع", 3),
                    PrintedLine("Kunafa", 3000, "كنافة"),
                ),
            net = 44000,
            vat = 2200,
            total = 46200,
            payment = PrintedPayment(PaidHow.card, cardEnding = "4821"),
        )

    private fun hotel(today: LocalDate) =
        PrintedReceipt(
            merchant =
                PrintedMerchant(
                    "Creekside Suites",
                    "أجنحة الخور",
                    "Port Saeed, Deira, Dubai",
                    "بور سعيد، ديرة، دبي",
                    "100518273600003",
                    "+971 4 555 0163",
                ),
            day = today.daysAgo(7),
            time = LocalTime(11, 20),
            number = "CS-20418",
            lines = listOf(PrintedLine("Deluxe room", 180000, "غرفة ديلوكس", 2)),
            net = 180000,
            vat = 9000,
            total = 189000,
            payment = PrintedPayment(PaidHow.card, cardEnding = "4821"),
        )

    private fun taxi(today: LocalDate) =
        PrintedReceipt(
            merchant = PrintedMerchant("City Hop Taxi", "سيتي هوب تاكسي", "Dubai", "دبي", phone = "+971 4 555 0190"),
            day = today.daysAgo(3),
            time = LocalTime(9, 12),
            number = "T-771204",
            kind = InvoiceKind.none,
            lines = listOf(PrintedLine("Trip fare 14.2 km", 3450, "أجرة الرحلة"), PrintedLine("Salik toll", 400, "رسوم سالك")),
            total = 3850,
            payment = PrintedPayment(PaidHow.cash, given = 5000),
        )

    private fun stationery(today: LocalDate) =
        PrintedReceipt(
            merchant =
                PrintedMerchant(
                    "Al Waha Stationery",
                    "مكتبة الواحة للقرطاسية",
                    "Al Karama, Dubai",
                    "الكرامة، دبي",
                    "100462918300003",
                    "+971 4 555 0127",
                ),
            day = today.daysAgo(5),
            time = LocalTime(10, 34),
            number = "30917",
            lines =
                listOf(
                    PrintedLine("A4 paper, 5 reams", 5775, "ورق طباعة خمس رزم"),
                    PrintedLine("Blue pens", 2100, "أقلام زرقاء"),
                    PrintedLine("Files", 1575, "ملفات حفظ", 3),
                ),
            net = 9000,
            vat = 450,
            total = 9450,
            payment = PrintedPayment(PaidHow.card),
            language = PaperLanguage.arabic,
            look = STATIONERY_LOOK,
        )

    private fun cloud(today: LocalDate) =
        PrintedReceipt(
            merchant = PrintedMerchant("CloudNest Hosting", address = "Harbour Street 12, Dublin, Ireland"),
            day = today.daysAgo(4),
            number = "CN-77120",
            kind = InvoiceKind.none,
            currency = "USD",
            lines = listOf(PrintedLine("Managed server, one month", 3900), PrintedLine("Backup storage 100 GB", 1000)),
            total = 4900,
            payment = PrintedPayment(PaidHow.card, cardEnding = "4821"),
            customer = PrintedCustomer("Seventh Dune Consulting", "Al Sufouh, Dubai"),
            paper = Paper.page,
        )

    private fun wrongVat(today: LocalDate) =
        PrintedReceipt(
            merchant =
                PrintedMerchant(
                    "Paperline Stationery",
                    "بيبرلاين للقرطاسية",
                    "Khalid Bin Al Waleed Road, Dubai",
                    "شارع خالد بن الوليد، دبي",
                    "100377120500003",
                    "+971 4 555 0135",
                ),
            day = today.daysAgo(6),
            time = LocalTime(15, 27),
            number = "PL-5562",
            lines = listOf(PrintedLine("A4 printer paper 80 g", 12000, "ورق طابعة", 5)),
            net = 12000,
            // Ten per cent, although the paper says five.
            vat = 1200,
            total = 13200,
            payment = PrintedPayment(PaidHow.card, cardEnding = "4821"),
        )

    private fun laptop(today: LocalDate) =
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
            day = today.daysAgo(3),
            number = "GCT-${today.year}-1187",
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
            customer = PrintedCustomer("Seventh Dune Consulting", "Al Sufouh, Dubai", "100482917300003"),
            language = PaperLanguage.both,
            paper = Paper.page,
        )

    /** A till that prints Latin digits, as nearly all do. */
    private const val STATIONERY_LOOK = 8
}
