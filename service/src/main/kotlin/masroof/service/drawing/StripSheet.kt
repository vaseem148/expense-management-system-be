package masroof.service.drawing

import masroof.core.receipt.PaidHow
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedReceipt

/** The strip of a till: 576 dots of print on paper that is a little wider. */
internal class StripSheet(
    private val receipt: PrintedReceipt,
) {
    private val look = Look(receipt)
    private val marks = mutableListOf<Mark>()
    private val english = receipt.language != PaperLanguage.arabic
    private val arabic = receipt.language != PaperLanguage.english

    /** The size at which so many letters of the till's font fill a line. */
    private val size: Double = (PRINT / look.columns) / look.face.widthOf("0", 1.0)
    private val step = size * 1.42
    private var y = MARGIN + size

    fun sheet(): Sheet {
        head()
        rule()
        facts()
        rule()
        receipt.lines.forEach(::item)
        rule()
        sums()
        foot()
        return Sheet(WIDTH, y + MARGIN, marks)
    }

    private fun head() {
        val merchant = receipt.merchant
        val name = if (english) merchant.name else merchant.nameAr ?: merchant.name
        centered(name, size * NAME, bold = true)
        if (english && arabic) merchant.nameAr?.let { centered(it, size * NAME, bold = true) }
        if (english) merchant.address?.let { centered(it) }
        if (arabic) merchant.addressAr?.let { centered(it) }
        merchant.phone?.let { centered(if (english) "Tel: $it" else "هاتف: $it") }
        merchant.trn?.let { centered(if (english) "${look.trn.en} $it" else "${look.trn.ar} $it") }
        y += step * 0.3
        if (english) centered(look.title.en, bold = true)
        if (arabic) centered(look.title.ar, bold = true)
    }

    private fun facts() {
        receipt.number?.let { number ->
            if (english) left("${look.number.en} $number") else right("${look.number.ar} $number")
        }
        val day = look.day(receipt.day)
        val time = receipt.time?.let(look::time)
        if (english) {
            val label = if (look.date.en.isEmpty()) "" else "${look.date.en} "
            print(label + day, LEFT, Align.LEFT)
            time?.let { print(it, RIGHT, Align.RIGHT) }
            y += step
        } else {
            right("${look.date.ar} $day")
            time?.let { right("الوقت: $it") }
        }
        if (english) look.chatter.forEach(::left)
    }

    private fun item(line: PrintedLine) {
        val amount = look.amount(line.total, receipt.currency)
        val each = look.amount(line.total / line.quantity, receipt.currency)
        val room = PRINT - width(amount) - width("0") * 2
        if (english) {
            when (look.lineStyle) {
                0 -> {
                    pair("${line.quantity} x ${line.text}".cut(room), amount)
                }

                1 -> {
                    pair("${line.text} ${line.quantity}".cut(room), amount)
                }

                else -> {
                    left(line.text.cut(PRINT))
                    pair("  ${line.quantity} x $each", amount)
                }
            }
            if (arabic) line.textAr?.let { left(it) }
        } else {
            pairAr("${look.digits(line.quantity.toString())} × ${line.textAr ?: line.text}", amount)
        }
    }

    private fun sums() {
        val currency = look.currency(receipt.currency)
        receipt.net?.let { sum(look.net, look.amount(it, receipt.currency)) }
        for (charge in receipt.charges) {
            sum(Label(charge.text, charge.textAr ?: charge.text), look.amount(charge.total, receipt.currency))
        }
        receipt.vat?.let { sum(look.vat(receipt.vatPercent), look.amount(it, receipt.currency)) }
        val total = look.amount(receipt.total, receipt.currency)
        y += step * 0.35
        if (look.currencyFirst) {
            sum(Label("${look.total.en} ${currency.en}", "${look.total.ar} (${currency.ar})"), total, TOTAL)
        } else {
            sum(look.total, if (english) "${currency.en} $total" else "$total ${currency.ar}", TOTAL)
        }
        y += step * 0.2
        receipt.payment?.let { payment ->
            val given = payment.given ?: receipt.total
            sum(look.paid(payment.how, payment.cardEnding), look.amount(given, receipt.currency))
            if (payment.how == PaidHow.cash && given > receipt.total) {
                sum(look.change, look.amount(given - receipt.total, receipt.currency))
            }
        }
        rule()
    }

    private fun foot() {
        if (english) centered(look.thanks.en)
        if (arabic) centered(look.thanks.ar)
        y += step * 0.3
        centered(if (english) Look.NOT_REAL.en else Look.NOT_REAL.ar, size * SMALL)
    }

    /** A sum with its label; in two languages when the paper has both and there is room for it. */
    private fun sum(
        label: Label,
        amount: String,
        scale: Double = 1.0,
    ) {
        val big = scale > 1.0
        if (!english) return pairAr(label.ar, amount, scale)
        if (arabic) {
            val taken = width(label.en, scale, big) + width(amount, scale, big) + 3 * width("0")
            if (taken + width(label.ar, scale, big) < PRINT) {
                print(label.ar, RIGHT - width(amount, scale, big) - width("0") * 1.5, Align.RIGHT, scale, big)
            }
        }
        pair(label.en, amount, scale)
    }

    private fun pair(
        left: String,
        right: String,
        scale: Double = 1.0,
    ) {
        print(left, LEFT, Align.LEFT, scale, bold = scale > 1.0)
        print(right, RIGHT, Align.RIGHT, scale, bold = scale > 1.0)
        y += step * scale
    }

    private fun pairAr(
        right: String,
        left: String,
        scale: Double = 1.0,
    ) {
        print(right, RIGHT, Align.RIGHT, scale, bold = scale > 1.0)
        print(left, LEFT, Align.LEFT, scale, bold = scale > 1.0)
        y += step * scale
    }

    private fun left(text: String) {
        if (text.hasArabic) print(text, RIGHT, Align.RIGHT) else print(text, LEFT, Align.LEFT)
        y += step
    }

    private fun right(text: String) {
        print(text, RIGHT, Align.RIGHT)
        y += step
    }

    /** As many lines as the text needs. */
    private fun centered(
        text: String,
        size: Double = this.size,
        bold: Boolean = false,
    ) {
        val scale = size / this.size
        var line = ""
        val lines = mutableListOf<String>()
        for (word in text.split(" ")) {
            val longer = if (line.isEmpty()) word else "$line $word"
            if (line.isNotEmpty() && width(longer, scale, bold) > PRINT) {
                lines += line
                line = word
            } else {
                line = longer
            }
        }
        lines += line
        for (part in lines) {
            print(part, WIDTH / 2, Align.CENTER, scale, bold)
            y += step * scale
        }
    }

    private fun rule() {
        y -= step * 0.45
        marks += Stroke(LEFT, y, PRINT, 2.0, look.dashedRules)
        y += step * 1.05
    }

    private fun print(
        text: String,
        x: Double,
        align: Align,
        scale: Double = 1.0,
        bold: Boolean = false,
    ) {
        marks += Print(text, x, y, faceOf(text, bold), size * scale, align)
    }

    private fun width(
        text: String,
        scale: Double = 1.0,
        bold: Boolean = false,
    ) = faceOf(text, bold).widthOf(text, size * scale)

    private fun faceOf(
        text: String,
        bold: Boolean,
    ) = (if (text.hasArabic) look.arabicFace else look.face).copy(bold = bold)

    /** Tills cut a long name off. */
    private fun String.cut(room: Double): String {
        var text = this
        while (text.isNotEmpty() && width(text) > room) text = text.dropLast(1)
        return text.trimEnd()
    }

    companion object {
        const val WIDTH = 656.0
        private const val PRINT = 576.0
        private const val LEFT = (WIDTH - PRINT) / 2
        private const val RIGHT = LEFT + PRINT
        private const val MARGIN = 40.0
        private const val NAME = 1.5
        private const val TOTAL = 1.25
        private const val SMALL = 0.8
    }
}
