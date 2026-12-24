package masroof.core.demo

import kotlinx.datetime.LocalDate
import masroof.core.calendar.UaeHolidays
import masroof.core.companyRuleBook
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Rate
import masroof.core.money.RateTable

/** One rate for all days is enough here. */
private val rates =
    RateTable(
        mapOf(
            Currency.USD to 3_672_500L,
            Currency.EUR to 4_310_000L,
            Currency.GBP to 4_905_000L,
            Currency.INR to 41_300L,
            Currency.SAR to 979_000L,
            Currency.QAR to 1_008_900L,
            Currency.SGD to 2_840_000L,
        ).mapValues { (_, micro) -> listOf(Rate(micro, LocalDate(2020, 1, 1))) },
    )

val ground = Ground(companyRuleBook, UaeHolidays.calendar, rates, financeAbove = Money.aed(500_000))
