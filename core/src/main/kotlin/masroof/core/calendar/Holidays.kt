package masroof.core.calendar

import kotlinx.datetime.LocalDate
import masroof.core.LocalText

/** A day on which the private sector of the UAE is closed. `expected`: the moon has not decided yet, or nobody has announced it. */
data class Holiday(
    val day: LocalDate,
    val name: LocalText,
    val expected: Boolean = false,
)

/** The public holidays that count. They come in from outside, so that a test can have its own. */
class Holidays(
    list: List<Holiday>,
) {
    private val byDay = list.associateBy(Holiday::day)

    val all: List<Holiday> = byDay.values.sortedBy(Holiday::day)

    fun on(day: LocalDate): Holiday? = byDay[day]

    /** Nobody is in the office: a weekend or a public holiday. */
    fun isClosed(day: LocalDate): Boolean = day.isWeekend || day in byDay
}
