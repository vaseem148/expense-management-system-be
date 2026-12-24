package masroof.core.calendar

import kotlinx.datetime.LocalDate
import masroof.core.LocalText

/**
 * The public holidays of the private sector in the UAE, 2025 to 2027.
 *
 * 2025 and 2026 are the days that the Ministry of Human Resources and Emiratisation (MoHRE) announced; some were moved to a Monday or a
 * Friday, as Cabinet Resolution 27 of 2024 allows. What had to wait for the moon is over and entered as it was: Ramadan had 29 days in
 * 2025 (Eid Al Fitr began on 30 March) and 30 days in 2026 (its last day, 19 March, is a holiday too).
 *
 * 2027: only New Year is announced. The other days are the dates that astronomers expect (Gulf News, "UAE public holidays 2027"); the moon,
 * or a decision to move a day, can change them. They are marked `expected`.
 */
object UaeHolidays {
    private val newYear = LocalText("New Year's Day", "رأس السنة الميلادية")
    private val eidAlFitr = LocalText("Eid Al Fitr", "عيد الفطر")
    private val arafat = LocalText("Arafat Day", "يوم عرفة")
    private val eidAlAdha = LocalText("Eid Al Adha", "عيد الأضحى")
    private val islamicNewYear = LocalText("Islamic New Year", "رأس السنة الهجرية")
    private val prophetsBirthday = LocalText("Prophet's Birthday", "المولد النبوي الشريف")
    private val nationalDay = LocalText("Eid Al Etihad (National Day)", "عيد الاتحاد")

    val list: List<Holiday> =
        buildList {
            announced(newYear, "2025-01-01")
            announced(eidAlFitr, "2025-03-30", "2025-03-31", "2025-04-01")
            announced(arafat, "2025-06-05")
            announced(eidAlAdha, "2025-06-06", "2025-06-07", "2025-06-08")
            announced(islamicNewYear, "2025-06-27")
            announced(prophetsBirthday, "2025-09-05")
            announced(nationalDay, "2025-12-01", "2025-12-02")

            announced(newYear, "2026-01-01")
            announced(eidAlFitr, "2026-03-19", "2026-03-20", "2026-03-21", "2026-03-22")
            announced(arafat, "2026-05-26")
            announced(eidAlAdha, "2026-05-27", "2026-05-28", "2026-05-29")
            announced(islamicNewYear, "2026-06-15")
            announced(prophetsBirthday, "2026-08-28")
            announced(nationalDay, "2026-12-02", "2026-12-03")

            announced(newYear, "2027-01-01")
            expected(eidAlFitr, "2027-03-09", "2027-03-10", "2027-03-11")
            expected(arafat, "2027-05-15")
            expected(eidAlAdha, "2027-05-16", "2027-05-17", "2027-05-18")
            expected(islamicNewYear, "2027-06-06")
            expected(prophetsBirthday, "2027-08-14")
            expected(nationalDay, "2027-12-02", "2027-12-03")
        }

    val calendar = Holidays(list)

    private fun MutableList<Holiday>.announced(
        name: LocalText,
        vararg days: String,
    ) = days.forEach { add(Holiday(LocalDate.parse(it), name)) }

    private fun MutableList<Holiday>.expected(
        name: LocalText,
        vararg days: String,
    ) = days.forEach { add(Holiday(LocalDate.parse(it), name, expected = true)) }
}

/** The fasting months of the same years (2027 expected). Nobody invites a client to lunch then. */
object Ramadan {
    val months: List<ClosedRange<LocalDate>> =
        listOf(
            LocalDate(2025, 3, 1)..LocalDate(2025, 3, 29),
            LocalDate(2026, 2, 18)..LocalDate(2026, 3, 19),
            LocalDate(2027, 2, 8)..LocalDate(2027, 3, 8),
        )

    operator fun contains(day: LocalDate): Boolean = months.any { day in it }
}
