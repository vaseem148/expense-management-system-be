package masroof.service.drawing

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import masroof.core.receipt.PaidHow
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedReceipt

/** An invoice on a sheet of A4, in points. Only Arabic: the same page seen in a mirror. */
internal class PageSheet(
    private val receipt: PrintedReceipt,
) {
    private val look = Look(receipt)
    private val marks = mutableListOf<Mark>()
    private val english = receipt.language != PaperLanguage.arabic
    private val both = receipt.language == PaperLanguage.both
    private var y = 72.0

    fun sheet(): Sheet {
        head()
        customer()
        table()
        sums()
        foot()
        return Sheet(WIDTH, HEIGHT, if (english) marks else marks.map(::mirrored))
    }

    private fun head() {
        val merchant = receipt.merchant
        print(if (english) merchant.name else merchant.nameAr ?: merchant.name, LEFT, y, 17.0, bold = true)
        print(word(look.title), RIGHT, y, 19.0, Align.RIGHT, bold = true)
        var left = y + 16
        val lines =
            listOfNotNull(
                merchant.nameAr.takeIf { both },
                if (english) merchant.address else merchant.addressAr,
                merchant.phone?.let { word(Label("Tel", "هاتف")) + " $it" },
                merchant.trn?.let { "${word(look.trn)} $it" },
            )
        for (line in lines) {
            print(line, LEFT, left)
            left += LINE
        }
        var right = y + 18
        if (both) {
            print(look.title.ar, RIGHT, right, 13.0, Align.RIGHT, bold = true)
            right += 18
        }
        val facts =
            listOfNotNull(
                receipt.number?.let { word(Label("Invoice No:", "رقم الفاتورة:")) to it },
                word(Label("Invoice Date:", "تاريخ الفاتورة:")) to look.day(receipt.day),
                if (receipt.payment?.how == PaidHow.transfer) {
                    word(Label("Due Date:", "تاريخ الاستحقاق:")) to look.day(receipt.day.plus(30, DateTimeUnit.DAY))
                } else {
                    null
                },
            )
        for ((label, value) in facts) {
            print(label, RIGHT - 92, right, align = Align.RIGHT)
            print(value, RIGHT, right, align = Align.RIGHT, bold = true)
            right += LINE
        }
        y = maxOf(left, right) + 14
    }

    private fun customer() {
        val customer = receipt.customer ?: return
        print(word(Label("Bill To", "فاتورة إلى")), LEFT, y, bold = true)
        y += LINE
        print(customer.name, LEFT, y, 11.0)
        y += LINE
        customer.address?.let {
            print(it, LEFT, y)
            y += LINE
        }
        customer.trn?.let {
            print("${word(Label("Customer TRN:", "الرقم الضريبي للعميل:"))} $it", LEFT, y)
            y += LINE
        }
        y += 14
    }

    private fun table() {
        marks += Shade(LEFT, y - 13, RIGHT - LEFT, 19.0, 228)
        row(
            word(Label("Description", "الوصف")),
            word(Label("Qty", "الكمية")),
            word(Label("Unit Price", "سعر الوحدة")),
            word(Label("Amount", "المبلغ")),
            bold = true,
        )
        for (line in receipt.lines) {
            row(
                if (english) line.text else line.textAr ?: line.text,
                look.digits(line.quantity.toString()),
                look.amount(line.total / line.quantity, receipt.currency),
                look.amount(line.total, receipt.currency),
            )
            if (both) {
                line.textAr?.let {
                    y -= 7
                    print(it, LEFT + 6, y, 9.0)
                    y += 20
                }
            }
            marks += Stroke(LEFT, y - 12, RIGHT - LEFT, 0.5)
        }
        y += 12
    }

    private fun row(
        text: String,
        quantity: String,
        each: String,
        amount: String,
        bold: Boolean = false,
    ) {
        print(text, LEFT + 6, y, bold = bold)
        print(quantity, QUANTITY, y, align = Align.RIGHT, bold = bold)
        print(each, EACH, y, align = Align.RIGHT, bold = bold)
        print(amount, RIGHT - 6, y, align = Align.RIGHT, bold = bold)
        y += 21
    }

    private fun sums() {
        val currency = word(look.currency(receipt.currency))
        receipt.net?.let { sum(look.net, look.amount(it, receipt.currency)) }
        for (charge in receipt.charges) {
            sum(Label(charge.text, charge.textAr ?: charge.text), look.amount(charge.total, receipt.currency))
        }
        receipt.vat?.let { sum(look.vat(receipt.vatPercent), look.amount(it, receipt.currency)) }
        marks += Stroke(SUMS, y - 11, RIGHT - SUMS, 1.0)
        y += 6
        sum(
            Label("${look.total.en} ($currency)", "${look.total.ar} ($currency)"),
            look.amount(receipt.total, receipt.currency),
            12.5,
            true,
        )
        receipt.payment?.let {
            y += 10
            print("${word(Label("Payment:", "طريقة الدفع:"))} ${word(look.paid(it.how, it.cardEnding))}", LEFT, y)
        }
    }

    private fun sum(
        label: Label,
        amount: String,
        size: Double = SIZE,
        bold: Boolean = false,
    ) {
        print(word(label), SUMS, y, size, bold = bold)
        print(amount, RIGHT - 6, y, size, Align.RIGHT, bold)
        y += size * 1.75
    }

    private fun foot() {
        print(word(look.thanks), WIDTH / 2, HEIGHT - 74, align = Align.CENTER)
        print(word(Look.NOT_REAL), WIDTH / 2, HEIGHT - 58, 8.5, Align.CENTER)
    }

    private fun word(label: Label): String = if (english) label.en else label.ar

    private fun print(
        text: String,
        x: Double,
        y: Double,
        size: Double = SIZE,
        align: Align = Align.LEFT,
        bold: Boolean = false,
    ) {
        marks += Print(text, x, y, if (text.hasArabic) look.arabicFace.copy(bold = bold) else Face(Face.PAGE, bold), size, align)
    }

    private fun mirrored(mark: Mark): Mark =
        when (mark) {
            is Print -> {
                mark.copy(
                    x = WIDTH - mark.x,
                    align =
                        when (mark.align) {
                            Align.LEFT -> Align.RIGHT
                            Align.RIGHT -> Align.LEFT
                            Align.CENTER -> Align.CENTER
                        },
                )
            }

            is Stroke -> {
                mark.copy(x = WIDTH - mark.x - mark.length)
            }

            is Shade -> {
                mark.copy(x = WIDTH - mark.x - mark.width)
            }
        }

    companion object {
        const val WIDTH = 595.0
        const val HEIGHT = 842.0
        private const val LEFT = 48.0
        private const val RIGHT = WIDTH - LEFT
        private const val QUANTITY = 350.0
        private const val EACH = 445.0
        private const val SUMS = 330.0
        private const val SIZE = 10.0
        private const val LINE = 14.5
    }
}
