package masroof.core.calendar

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

class CalendarTest :
    StringSpec({
        "the weekend is Saturday and Sunday, not Friday" {
            LocalDate(2026, 12, 18).isWeekend shouldBe false
            LocalDate(2026, 12, 19).isWeekend shouldBe true
            LocalDate(2026, 12, 20).isWeekend shouldBe true
            LocalDate(2026, 12, 21).isWeekend shouldBe false
        }

        "a quarter has its first and its last day, over the end of a year too" {
            val quarter = Quarter.of(LocalDate(2026, 12, 24))
            quarter.toString() shouldBe "2026-Q4"
            quarter.startsOn shouldBe LocalDate(2026, 10, 1)
            quarter.endsOn shouldBe LocalDate(2026, 12, 31)
            quarter.next() shouldBe Quarter(2027, 1)
            Quarter(2027, 1).previous() shouldBe quarter
            Quarter(2028, 1).endsOn shouldBe LocalDate(2028, 3, 31)
            (LocalDate(2026, 9, 30) in quarter) shouldBe false
            (LocalDate(2026, 10, 1) in quarter) shouldBe true
            (LocalDate(2027, 1, 1) in quarter) shouldBe false
        }

        "every day of three years is in exactly the quarter that says so" {
            var day = LocalDate(2025, 1, 1)
            while (day.year < 2028) {
                (day in Quarter.of(day)) shouldBe true
                day = day.plus(1, DateTimeUnit.DAY)
            }
        }

        "a quarter is read as the contract writes it" {
            Quarter.parse("2026-Q4") shouldBe Quarter(2026, 4)
            listOf("2026-Q5", "2026-Q0", "2026-4", "1999-Q1", "2026-Q4 ", "").forEach { Quarter.parse(it) shouldBe null }
        }

        "the holidays of three years: no day twice, 2025 and 2026 announced, 2027 mostly expected" {
            val list = UaeHolidays.list
            list.map(Holiday::day).shouldBeUnique()
            list.filter { it.day.year == 2025 } shouldHaveSize 12
            list.filter { it.day.year == 2026 } shouldHaveSize 13
            list.filter { it.day.year == 2027 } shouldHaveSize 12
            list.filter(Holiday::expected).map { it.day.year }.toSet() shouldBe setOf(2027)
            list.filter { it.day.year == 2027 && !it.expected }.map(Holiday::day) shouldBe listOf(LocalDate(2027, 1, 1))
        }

        "a closed day is a weekend or a holiday" {
            val calendar = UaeHolidays.calendar
            calendar.on(LocalDate(2026, 12, 2))?.name?.en shouldBe "Eid Al Etihad (National Day)"
            calendar.isClosed(LocalDate(2026, 12, 3)) shouldBe true
            calendar.isClosed(LocalDate(2026, 12, 4)) shouldBe false
            calendar.isClosed(LocalDate(2026, 12, 5)) shouldBe true
            // in 2025 the second day was moved to the Monday before
            calendar.isClosed(LocalDate(2025, 12, 1)) shouldBe true
            calendar.isClosed(LocalDate(2025, 12, 3)) shouldBe false
        }

        "Eid Al Fitr begins the day after Ramadan, or on its last day when the month had thirty" {
            Ramadan.months.forEach { month ->
                val firstDayOff = UaeHolidays.list.first { it.name.en == "Eid Al Fitr" && it.day.year == month.start.year }.day
                (firstDayOff == month.endInclusive || firstDayOff == month.endInclusive.plus(1, DateTimeUnit.DAY)) shouldBe true
            }
            (LocalDate(2026, 3, 1) in Ramadan) shouldBe true
            (LocalDate(2026, 3, 20) in Ramadan) shouldBe false
        }
    })
