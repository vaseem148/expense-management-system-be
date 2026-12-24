package masroof.core.calendar

import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * The one place that knows which day it is. Moments are stored in UTC, days are plain dates, and a day begins at midnight
 * in Dubai (UTC+4, no summer time).
 */
object Dubai {
    val zone: TimeZone = TimeZoneContext.System.get("Asia/Dubai")

    fun today(clock: Clock): LocalDate = dayOf(clock.now())

    fun dayOf(moment: Instant): LocalDate = moment.toLocalDateTime(zone).date

    fun startOf(day: LocalDate): Instant = day.atStartOfDayIn(zone)
}

/** Saturday and Sunday: the weekend of the UAE since January 2022. */
val LocalDate.isWeekend: Boolean get() = dayOfWeek == DayOfWeek.SATURDAY || dayOfWeek == DayOfWeek.SUNDAY
