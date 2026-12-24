package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import masroof.core.calendar.Dubai
import masroof.core.calendar.Holidays
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** When people sit at their desks: on working days between nine and six. */
internal class Desk(
    private val holidays: Holidays,
) {
    /** This moment when somebody works then, else a moment on the next morning on which somebody does. */
    fun at(moment: Instant): Instant {
        val time = moment.toLocalDateTime(Dubai.zone)
        val day = if (time.hour >= CLOSES) time.date.plus(1, DateTimeUnit.DAY) else time.date
        val isNow = time.hour in OPENS until CLOSES && !holidays.isClosed(day)
        return if (isNow) moment else morning(day) + (time.minute + time.hour * 3).minutes
    }

    fun after(
        moment: Instant,
        wait: Duration,
    ): Instant = at(moment + wait)

    private fun morning(from: LocalDate): Instant = Dubai.startOf(openDay(from)) + OPENS.hours

    /** This day, or the next one on which the office is open. */
    fun openDay(from: LocalDate): LocalDate {
        var day = from
        while (holidays.isClosed(day)) day = day.plus(1, DateTimeUnit.DAY)
        return day
    }

    private companion object {
        const val OPENS = 9
        const val CLOSES = 18
    }
}
