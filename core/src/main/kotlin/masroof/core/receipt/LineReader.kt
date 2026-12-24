package masroof.core.receipt

import masroof.core.money.Currency
import masroof.core.money.Money

/** What was bought: the rows between the head of a receipt and its sums. */
internal class LineReader(
    private val rows: List<Row>,
    private val currency: Currency,
) {
    fun read(): List<FoundLine> {
        val end = rows.indexOfFirst { Labels.kindOf(it) in sums && PrintedAmounts.of(it, currency.decimals).isNotEmpty() }
        if (end <= 0) return emptyList()
        val lines = mutableListOf<FoundLine>()
        var name: String? = null
        for (row in rows.subList(0, end)) {
            val amounts = PrintedAmounts.of(row, currency.decimals).filter { !it.whole }
            val words = textOf(row, amounts)
            when {
                amounts.isEmpty() -> {
                    name = words.takeIf { it.count(Char::isLetter) >= 3 && !isHead(row) }
                }

                else -> {
                    val (quantity, text) = quantityIn(words)
                    val ownText = text.takeIf { it.count(Char::isLetter) >= 2 }
                    val label = ownText ?: name
                    if (label != null && row.words.sumOf(Word::confidence) / row.words.size >= READABLE) {
                        val total = amounts.last()
                        val count = quantity ?: amounts.firstOrNull()?.let { each -> timesIn(each.value, total.value) }
                        lines += FoundLine(label.take(LONGEST), count, Money(total.value, currency))
                    }
                    name = null
                }
            }
        }
        return lines.take(MOST)
    }

    /** Number, day, TRN, phone: nothing of this was bought. */
    private fun isHead(row: Row): Boolean =
        Labels.saysTrn(row) || Labels.saysDate(row) || Labels.isContact(row) ||
            (Labels.hasNumberLabel(row) && row.words.size <= 5)

    /** The row without its sums, in the direction in which it is read. */
    private fun textOf(
        row: Row,
        amounts: List<PrintedAmount>,
    ): String {
        val words = row.words.filter { word -> amounts.none { word.left >= it.left && word.right <= it.right } }
        return (if (row.hasArabic) words.reversed() else words)
            .joinToString(
                " ",
            ) { Letters.plain(it.text) }
            .trim(' ', '-', '.', ':', '|')
    }

    private fun quantityIn(text: String): Pair<Int?, String> {
        val before = quantityBefore.find(text)
        if (before != null) return before.groupValues[1].toInt().takeIf { it > 0 } to text.substring(before.range.last + 1).trim()
        val after = quantityBehind.find(text)
        if (after != null) return after.groupValues[1].toInt().takeIf { it > 0 } to text.substring(0, after.range.first).trim()
        return null to text
    }

    /** 2 x 3.00 = 6.00: the quantity is what the two sums say. */
    private fun timesIn(
        each: Long,
        total: Long,
    ): Int? = if (each > 0 && total % each == 0L && total / each in 2..999) (total / each).toInt() else null

    private companion object {
        const val MOST = 40
        const val LONGEST = 120
        const val READABLE = 55
        val sums = setOf(RowKind.TOTAL, RowKind.NET, RowKind.VAT)
        val quantityBefore = Regex("^([0-9]{1,3})\\s*[xX@*]?\\s+(?=\\p{L})|^([0-9]{1,3})\\s*[xX@*]\\s*$")
        val quantityBehind = Regex("\\s[xX]?([0-9]{1,3})$")
    }
}
