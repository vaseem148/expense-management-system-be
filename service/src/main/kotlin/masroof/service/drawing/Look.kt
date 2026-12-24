package masroof.service.drawing

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import masroof.core.money.Currency
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PaidHow
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedReceipt
import kotlin.random.Random

/** The same word in both languages. */
internal data class Label(
    val en: String,
    val ar: String,
)

/**
 * What makes the till of one shop different from the next one: its font, its words, how it writes a day and an amount. All of it follows
 * from one number, so the same shop always prints in the same way.
 */
internal class Look(
    receipt: PrintedReceipt,
) {
    private val random = Random(receipt.look ?: receipt.merchant.name.fold(7) { sum, letter -> sum * 31 + letter.code })
    val language: PaperLanguage = receipt.language
    val face = Face(oneOf(Face.TILLS))
    val arabicFace = Face(oneOf(Face.ARABIC))
    val columns: Int = oneOf(listOf(34, 38, 42, 46))
    val dashedRules: Boolean = random.nextBoolean()
    val title: Label =
        when (receipt.kind) {
            InvoiceKind.none -> {
                oneOf(listOf(Label("RECEIPT", "إيصال"), Label("CASH MEMO", "سند قبض"), Label("Receipt", "إيصال دفع")))
            }

            InvoiceKind.simplified -> {
                oneOf(
                    listOf(
                        Label("TAX INVOICE", "فاتورة ضريبية"),
                        Label("SIMPLIFIED TAX INVOICE", "فاتورة ضريبية مبسطة"),
                        Label("Simplified Tax Invoice", "فاتورة ضريبية مبسطة"),
                        Label("Tax Invoice", "فاتورة ضريبية"),
                    ),
                )
            }

            InvoiceKind.full -> {
                Label("TAX INVOICE", "فاتورة ضريبية")
            }
        }
    val trn =
        oneOf(listOf(Label("TRN:", "الرقم الضريبي:"), Label("TRN No:", "رقم التسجيل الضريبي:"), Label("TRN", "الرقم الضريبي")))
    val number =
        oneOf(
            listOf(
                Label("Invoice No:", "رقم الفاتورة:"),
                Label("Receipt No:", "رقم الإيصال:"),
                Label("Bill No:", "رقم الفاتورة:"),
                Label("Inv #", "رقم الفاتورة:"),
            ),
        )
    val date = oneOf(listOf(Label("Date:", "التاريخ:"), Label("Bill Date:", "التاريخ:"), Label("", "التاريخ:")))
    val net =
        oneOf(
            listOf(
                Label("Subtotal", "المجموع الفرعي"),
                Label("Sub Total", "المجموع قبل الضريبة"),
                Label("Taxable Amount", "المبلغ الخاضع للضريبة"),
                Label("Total excl. VAT", "المجموع بدون الضريبة"),
            ),
        )
    private val vatStyle = random.nextInt(4)
    val total =
        oneOf(
            listOf(
                Label("TOTAL", "الإجمالي"),
                Label("Total", "المجموع"),
                Label("GRAND TOTAL", "المجموع الكلي"),
                Label("Amount Due", "المبلغ المستحق"),
                Label("Total incl. VAT", "الإجمالي شامل الضريبة"),
                Label("NET TOTAL", "الإجمالي"),
            ),
        )
    val cash = oneOf(listOf(Label("CASH", "نقدا"), Label("Cash Tendered", "المبلغ المدفوع نقدا"), Label("Paid Cash", "نقدا")))
    val change = oneOf(listOf(Label("CHANGE", "الباقي"), Label("Change", "المتبقي"), Label("Balance", "الباقي")))
    private val cardName = oneOf(listOf("VISA", "MASTERCARD", "Visa Debit", "CARD"))
    val transfer = Label("Bank transfer", "تحويل بنكي")
    val currencyFirst: Boolean = random.nextInt(3) > 0
    private val thousands: Boolean = random.nextInt(4) > 0
    private val dayStyle = random.nextInt(6)
    private val clockOfTwelve = random.nextInt(3) == 0
    val lineStyle = random.nextInt(3)
    val chatter: List<String> =
        listOf(
            "Cashier: ${oneOf(listOf("Anil", "Maricel", "Yusuf", "Priya", "Omar"))}",
            "POS ${random.nextInt(1, 9)}",
            "Table: ${random.nextInt(1, 40)}",
            "Items: ${receipt.lines.sumOf { it.quantity }}",
        ).shuffled(random).take(random.nextInt(0, 3))
    val thanks =
        oneOf(
            listOf(
                Label("Thank you, visit again", "شكرا لزيارتكم"),
                Label("THANK YOU", "شكرا لكم"),
                Label("Have a nice day", "نتمنى لكم يوما سعيدا"),
            ),
        )

    /** Only tills that print nothing but Arabic use the digits of the east, and not all of them. */
    private val easternDigits: Boolean = language == PaperLanguage.arabic && random.nextInt(3) == 0

    fun vat(percent: Int): Label =
        when (vatStyle) {
            0 -> Label("VAT $percent%", "ضريبة القيمة المضافة $percent%")
            1 -> Label("VAT ($percent%)", "ضريبة القيمة المضافة ($percent%)")
            2 -> Label("VAT @ $percent%", "الضريبة $percent%")
            else -> Label("Total VAT $percent%", "قيمة الضريبة $percent%")
        }

    fun card(ending: String?): Label =
        if (ending == null) Label(cardName, "بطاقة") else Label("$cardName ****$ending", "بطاقة ****$ending")

    fun day(day: LocalDate): String {
        val dd = two(day.day)
        val mm = two(day.month.ordinal + 1)
        val yyyy = day.year.toString()
        val month = MONTHS[day.month.ordinal]
        val text =
            when (if (language == PaperLanguage.arabic) dayStyle % 3 else dayStyle) {
                0 -> "$dd/$mm/$yyyy"
                1 -> "$dd-$mm-$yyyy"
                2 -> "$yyyy-$mm-$dd"
                3 -> "$dd $month $yyyy"
                4 -> "$dd-${month.uppercase()}-$yyyy"
                else -> "$dd/$mm/${yyyy.takeLast(2)}"
            }
        return digits(text)
    }

    fun time(time: LocalTime): String {
        val minutes = two(time.minute)
        if (!clockOfTwelve || language == PaperLanguage.arabic) return digits("${two(time.hour)}:$minutes")
        return "${two((time.hour + 11) % 12 + 1)}:$minutes ${if (time.hour < 12) "AM" else "PM"}"
    }

    fun amount(
        amount: Long,
        currency: String,
    ): String {
        val decimals = Currency.of(currency)?.decimals ?: 2
        val digits =
            kotlin.math
                .abs(amount)
                .toString()
                .padStart(decimals + 1, '0')
        val whole = digits.dropLast(decimals)
        val grouped =
            if (thousands) {
                whole
                    .reversed()
                    .chunked(3)
                    .joinToString(",")
                    .reversed()
            } else {
                whole
            }
        val sign = if (amount < 0) "-" else ""
        return digits(sign + grouped + if (decimals == 0) "" else ".${digits.takeLast(decimals)}")
    }

    fun digits(text: String): String =
        if (easternDigits) {
            text
                .map {
                    if (it in
                        '0'..'9'
                    ) {
                        '٠' + (it - '0')
                    } else {
                        it
                    }
                }.joinToString("")
        } else {
            text
        }

    fun currency(code: String): Label = if (code == "AED") Label("AED", "درهم") else Label(code, code)

    fun paid(
        how: PaidHow,
        cardEnding: String?,
    ): Label =
        when (how) {
            PaidHow.cash -> cash
            PaidHow.card -> card(cardEnding)
            PaidHow.transfer -> transfer
        }

    private fun <T> oneOf(all: List<T>): T = all[random.nextInt(all.size)]

    private fun two(number: Int) = number.toString().padStart(2, '0')

    companion object {
        val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

        /** On every paper that is drawn here. */
        val NOT_REAL = Label("Sample. Not a real receipt.", "نموذج وليس إيصالا حقيقيا")
    }
}
