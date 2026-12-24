package masroof.service.money

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Rate

class DailyRatesTest :
    StringSpec({
        val days = generateSequence(LocalDate(2025, 1, 1)) { it.plus(1, DateTimeUnit.DAY) }.takeWhile { it.year < 2028 }.toList()

        "a dollar is worth 3.6725 dirhams on every day" {
            days.forEach { DailyRates.on(it, Currency.USD)?.micro shouldBe 3_672_500 }
            DailyRates.on(LocalDate(2026, 12, 23), Currency.USD)!!.toAed(Money(4_900, Currency.USD)) shouldBe Money.aed(17_995)
        }

        "a dirham is a dirham, also on a Sunday" {
            DailyRates.on(LocalDate(2026, 12, 20), Currency.AED) shouldBe Rate(1_000_000, LocalDate(2026, 12, 20))
        }

        "on a weekend the rate of Friday counts" {
            val friday = DailyRates.on(LocalDate(2026, 12, 18), Currency.EUR).shouldNotBeNull()
            friday.day shouldBe LocalDate(2026, 12, 18)
            DailyRates.on(LocalDate(2026, 12, 19), Currency.EUR) shouldBe friday
            DailyRates.on(LocalDate(2026, 12, 20), Currency.EUR) shouldBe friday
            DailyRates.on(LocalDate(2026, 12, 21), Currency.EUR)!!.day shouldBe LocalDate(2026, 12, 21)
        }

        "every currency has a rate on every day, and none jumps" {
            Currency.entries.forEach { currency ->
                days.zipWithNext().forEach { (day, next) ->
                    val today = DailyRates.on(day, currency).shouldNotBeNull().micro
                    val tomorrow = DailyRates.on(next, currency).shouldNotBeNull().micro
                    // One percent in a day would be news; on a chart it would look like a mistake.
                    (tomorrow - today) shouldBeInRange -(today / 100)..today / 100
                }
            }
        }

        "the same day has the same rate, also in a year" {
            // The demo company is written from these numbers: they must not move under it.
            DailyRates.on(LocalDate(2026, 3, 3), Currency.EUR) shouldBe DailyRates.on(LocalDate(2026, 3, 3), Currency.EUR)
            days
                .map { DailyRates.on(it, Currency.EUR)!!.micro }
                .distinct()
                .size
                .toLong() shouldBeInRange 500L..800L
        }

        "before 2015 there is none" {
            DailyRates.on(LocalDate(2014, 12, 31), Currency.EUR).shouldBeNull()
        }
    })
