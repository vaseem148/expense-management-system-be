package masroof.core.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.datetime.LocalDate

class RatesTest :
    StringSpec({
        val friday = LocalDate(2026, 12, 18)
        val monday = LocalDate(2026, 12, 21)

        "dollars, dinars and yen become fils with their own decimals" {
            Rate(3_672_500, friday).toAed(Money(4_900, Currency.USD)) shouldBe Money.aed(17_995)
            Rate(11_953_100, friday).toAed(Money(1_000, Currency.KWD)) shouldBe Money.aed(1_195)
            Rate(24_310, friday).toAed(Money(10_000, Currency.JPY)) shouldBe Money.aed(24_310)
        }

        "it is rounded once, half up, at the end" {
            // 2 cents are 7.345 fils, 100 cents are 367.25, 200 cents 734.5
            Rate(3_672_500, friday).toAed(Money(2, Currency.USD)) shouldBe Money.aed(7)
            Rate(3_672_500, friday).toAed(Money(200, Currency.USD)) shouldBe Money.aed(735)
        }

        "a dirham stays a dirham" {
            checkAll(Arb.long(-1_000_000_000_000, 1_000_000_000_000)) {
                Rate.dirham(friday).toAed(Money.aed(it)) shouldBe
                    Money.aed(it)
            }
        }

        "the largest amount that can be typed does not overflow" {
            Rate(1_000_000_000_000, friday).toAed(Money(1_000_000, Currency.USD)).amount shouldBe 1_000_000_000_000
        }

        "a weekend has the rate of the Friday before, and the day before the first rate has none" {
            val table = RateTable(mapOf(Currency.EUR to listOf(Rate(4_300_000, monday), Rate(4_287_300, friday))))
            table.on(LocalDate(2026, 12, 20), Currency.EUR) shouldBe Rate(4_287_300, friday)
            table.on(monday, Currency.EUR) shouldBe Rate(4_300_000, monday)
            table.on(LocalDate(2026, 12, 17), Currency.EUR) shouldBe null
            table.on(monday, Currency.GBP) shouldBe null
            table.on(monday, Currency.AED) shouldBe Rate(1_000_000, monday)
        }

        "a rate of zero is no rate" {
            shouldThrow<IllegalArgumentException> { Rate(0, friday) }
        }
    })
