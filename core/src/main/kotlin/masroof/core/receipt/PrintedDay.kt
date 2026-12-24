package masroof.core.receipt

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** A day that is written somewhere on a receipt. */
internal data class PrintedDay(
    val day: LocalDate,
    /** 12/03 can be read in two ways; written out, or beyond the 12th, it cannot. */
    val ambiguous: Boolean,
    /** Written with the name of the month. */
    val spelled: Boolean,
    val confidence: Int,
)

/** Finds days, as they are written in the UAE: the day before the month. */
internal object PrintedDays {
    private val months: List<List<String>> =
        listOf(
            listOf("jan", "january", "يناير"),
            listOf("feb", "february", "فبراير"),
            listOf("mar", "march", "مارس"),
            listOf("apr", "april", "ابريل", "أبريل", "إبريل"),
            listOf("may", "مايو"),
            listOf("jun", "june", "يونيو"),
            listOf("jul", "july", "يوليو"),
            listOf("aug", "august", "اغسطس", "أغسطس"),
            listOf("sep", "sept", "september", "سبتمبر"),
            listOf("oct", "october", "اكتوبر", "أكتوبر"),
            listOf("nov", "november", "نوفمبر"),
            listOf("dec", "december", "ديسمبر"),
        )
    private val monthNames = months.flatten().sortedByDescending(String::length).joinToString("|")
    private const val BETWEEN = "\\s*[-/. ,']\\s*"
    private val yearFirst = Regex("(?<![0-9])(20[0-9]{2})\\s*[-/.]\\s*([0-9]{1,2})\\s*[-/.]\\s*([0-9]{1,2})(?![0-9])")
    private val dayFirst = Regex("(?<![0-9])([0-9]{1,2})\\s*([-/.])\\s*([0-9]{1,2})\\s*\\2\\s*(20[0-9]{2}|[0-9]{2})(?![0-9])")
    private val spelledDayFirst =
        Regex(
            "(?<![0-9])([0-9]{1,2})(?:st|nd|rd|th)?(?:$BETWEEN)?($monthNames)\\p{L}{0,3}(?:$BETWEEN)?(20[0-9]{2}|[0-9]{2})(?![0-9:])",
        )
    private val spelledMonthFirst =
        Regex("(?<!\\p{L})($monthNames)\\p{L}{0,3}$BETWEEN([0-9]{1,2})(?:st|nd|rd|th)?$BETWEEN(20[0-9]{2})(?![0-9])")

    /** Every day in the row that lies in the years in which receipts make sense. */
    fun of(
        row: Row,
        today: LocalDate,
    ): List<PrintedDay> {
        val found = of(row.words, today)
        // "20 December 2026" in Arabic stands on the paper with its year on the left.
        return if (row.hasArabic) (found + of(row.words.reversed(), today)).distinctBy(PrintedDay::day) else found
    }

    private fun of(
        words: List<Word>,
        today: LocalDate,
    ): List<PrintedDay> {
        val text = words.joinToString(" ") { Letters.plain(it.text) }.lowercase()
        val found = mutableListOf<Pair<Int, PrintedDay>>()

        fun add(
            at: Int,
            day: LocalDate?,
            ambiguous: Boolean,
            spelled: Boolean,
            confidence: Int,
        ) {
            if (day != null && found.none { it.first == at }) found += at to PrintedDay(day, ambiguous, spelled, confidence)
        }

        for (match in spelledDayFirst.findAll(text)) {
            val (day, month, year) = match.destructured
            add(
                match.range.first,
                dayOf(year, monthOf(month), day),
                ambiguous = false,
                spelled = true,
                confidence(words, match.range),
            )
        }
        for (match in spelledMonthFirst.findAll(text)) {
            val (month, day, year) = match.destructured
            add(
                match.range.first,
                dayOf(year, monthOf(month), day),
                ambiguous = false,
                spelled = true,
                confidence(words, match.range),
            )
        }
        for (match in yearFirst.findAll(text)) {
            val (year, month, day) = match.destructured
            add(
                match.range.first,
                dayOf(year, month.toInt(), day),
                ambiguous = false,
                spelled = false,
                confidence(words, match.range),
            )
        }
        for (match in dayFirst.findAll(text)) {
            val (first, _, second, year) = match.destructured
            val here = dayOf(year, second.toInt(), first)
            val abroad = dayOf(year, first.toInt(), second)
            val ambiguous = here != null && abroad != null && here != abroad
            // 03/14/2026 is only possible as an American date, and so is a day that would lie in the future.
            val day = if (here == null || (abroad != null && here > today && abroad <= today)) abroad else here
            add(match.range.first, day, ambiguous, spelled = false, confidence(words, match.range))
        }
        return found
            .sortedBy { it.first }
            .map { it.second }
            .filter { it.day.year >= FIRST_YEAR && today.daysUntil(it.day) <= 366 }
    }

    private fun monthOf(name: String): Int = months.indexOfFirst { name in it } + 1

    private fun dayOf(
        year: String,
        month: Int,
        day: String,
    ): LocalDate? {
        val fullYear = year.toInt().let { if (it < 100) 2000 + it else it }
        // 31/02 is a misread day, not an error.
        return LocalDate.orNull(fullYear, month, day.toInt())
    }

    /** The least sure word of those that the text in this range comes from. */
    private fun confidence(
        words: List<Word>,
        range: IntRange,
    ): Int {
        var at = 0
        var least = 100
        for (word in words) {
            val end = at + Letters.plain(word.text).length
            if (at <= range.last && end > range.first) least = minOf(least, word.confidence)
            at = end + 1
        }
        return least
    }

    private const val FIRST_YEAR = 2015
}
