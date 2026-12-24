package masroof.service.csv

import kotlinx.datetime.LocalDate
import masroof.core.money.Money

/**
 * A CSV file that opens in Excel with a double click and that a bank can take in: UTF-8 with a byte order mark (without it Excel turns
 * Arabic names into noise), commas, lines that end with CRLF as RFC 4180 says.
 *
 * A row takes only [Cell]s and no strings. So nobody can forget what [Cell.text] does.
 */
class Csv(
    vararg header: String,
) {
    private val columns = header.size
    private val out = StringBuilder(BYTE_ORDER_MARK)

    init {
        row(header.map(Cell::text))
    }

    fun row(vararg cells: Cell) = row(cells.asList())

    private fun row(cells: List<Cell>) {
        require(cells.size == columns) { "${cells.size} cells in a table with $columns columns" }
        cells.joinTo(out, separator = ",", postfix = "\r\n", transform = Cell::written)
    }

    override fun toString(): String = out.toString()

    private companion object {
        const val BYTE_ORDER_MARK = "\uFEFF"
    }
}

class Cell private constructor(
    val written: String,
) {
    companion object {
        /**
         * Words that somebody has typed or that stood on a receipt. A spreadsheet takes a cell that begins with = + - @ for a formula and runs
         * it, on the computer of whoever opens the file; an apostrophe in front of it stops that. The same after a comma or a semicolon inside
         * of the text: an Excel that was set up in Germany or France begins a new cell there.
         */
        fun text(value: String?): Cell {
            val line = value.orEmpty().map { if (it.isISOControl() || it in LINE_ENDS) ' ' else it }.joinToString("")
            val safe = FORMULA.replace(line.trim(), "$1'$2")
            return Cell(if (safe.any { it in "\",;" }) "\"${safe.replace("\"", "\"\"")}\"" else safe)
        }

        /** Without the currency, which stands in the head of the column. A minus stays a minus: this number was written by us. */
        fun amount(value: Money): Cell = Cell(value.toString().substringAfter(' '))

        fun day(value: LocalDate?): Cell = Cell(value?.toString().orEmpty())

        private val FORMULA = Regex("""(^|[,;])([\s"']*[=+\-@＝＋－＠])""")
        private const val LINE_ENDS = "\u2028\u2029"
    }
}
