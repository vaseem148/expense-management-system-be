package masroof.service.csv

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.kotest.property.Arb
import io.kotest.property.arbitrary.element
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.map
import io.kotest.property.checkAll
import kotlinx.datetime.LocalDate
import masroof.core.money.Currency
import masroof.core.money.Money

class CsvTest :
    StringSpec({
        "Excel recognises the file, and Arabic names stay as they are" {
            val csv = Csv("Day", "Name", "AED")
            csv.row(Cell.day(LocalDate(2026, 12, 24)), Cell.text("بريا ناير"), Cell.amount(Money.aed(46_200)))
            csv.toString() shouldBe "\uFEFFDay,Name,AED\r\n2026-12-24,بريا ناير,462.00\r\n"
        }

        "commas, quotes and line ends stay inside of their cell" {
            Cell.text("Nair, Priya").written shouldBe "\"Nair, Priya\""
            Cell.text("Cafe \"Dune\"").written shouldBe "\"Cafe \"\"Dune\"\"\""
            Cell.text("first\r\nsecond").written shouldBe "first  second"
            Cell.text(null).written shouldBe ""
        }

        "an amount is written with the decimals of its currency, a minus stays a minus" {
            Cell.amount(Money.aed(-5)).written shouldBe "-0.05"
            Cell.amount(Money(1_250, Currency.KWD)).written shouldBe "1.250"
            Cell.amount(Money(980, Currency.JPY)).written shouldBe "980"
        }

        "a name that is a formula is only a name" {
            Cell.text("=HYPERLINK(\"http://evil.example\")").written shouldStartWith "\"'="
            Cell.text("@SUM(1+1)*cmd|' /C calc'!A0").written shouldStartWith "'@"
            Cell.text("\t=1+1").written shouldBe "'=1+1"
            Cell.text("＝1+1").written shouldBe "'＝1+1"
            Cell.text("Karak + more").written shouldBe "Karak + more"
        }

        "whatever a text is made of, no cell begins with a formula, whichever sign the spreadsheet takes for the end of a cell" {
            val nasty = Arb.element(listOf("=", "+", "-", "@", ",", ";", "\"", "'", " ", "\t", "\n", "\r", "a", "1", "＝", "ناير"))
            checkAll(2_000, Arb.list(nasty, 0..8).map { it.joinToString("") }) { text ->
                val csv = Csv("First", "Second", "Third")
                csv.row(Cell.text("before"), Cell.text(text), Cell.text(text))
                val line = csv.toString().split("\r\n")[1]
                cellsOf(line, ',').size shouldBe 3
                for (separator in listOf(',', ';')) {
                    cellsOf(line, separator).none { it.trimStart().firstOrNull() in FORMULA_SIGNS } shouldBe true
                }
            }
        }
    })

private val FORMULA_SIGNS = setOf('=', '+', '-', '@', '＝', '＋', '－', '＠')

/** Cuts a line as a spreadsheet does: quotes count only at the beginning of a cell. */
private fun cellsOf(
    line: String,
    separator: Char,
): List<String> {
    val cells = mutableListOf<String>()
    var at = 0
    while (true) {
        val cell = StringBuilder()
        if (line.getOrNull(at) == '"') {
            at++
            while (at < line.length) {
                if (line[at] == '"') {
                    if (line.getOrNull(at + 1) != '"') break
                    at++
                }
                cell.append(line[at++])
            }
            at++
        }
        while (at < line.length && line[at] != separator) cell.append(line[at++])
        cells += cell.toString()
        if (at >= line.length) return cells
        at++
    }
}
