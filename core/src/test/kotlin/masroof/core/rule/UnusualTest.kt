package masroof.core.rule

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import masroof.core.category
import masroof.core.expense
import masroof.core.expense.CategoryCode
import masroof.core.money.Money.Companion.aed

class UnusualTest :
    StringSpec({
        fun unusual(
            fils: Long,
            person: List<Long>?,
            company: List<Long>? = null,
            code: CategoryCode = CategoryCode.taxi,
            units: Int = 1,
        ): FindingDetails? {
            val usual = mapOf(category(code).id to Usual(person?.let(Spread::of), company?.let(Spread::of)))
            return details(FindingCode.unusual_amount, expense(fils = fils, code = code, units = units), Elsewhere(usual = usual))
        }

        val taxis = listOf<Long>(3_500, 4_000, 4_200, 4_500, 4_500, 4_800, 5_200, 6_000)

        "median and spread of a list, odd and even, and of nothing" {
            Spread.of(listOf(300, 100, 200)) shouldBe Spread(200, 100, 3)
            Spread.of(taxis) shouldBe Spread(4_500, 400, 8)
            Spread.of(emptyList()) shouldBe null
        }

        "far above what this person usually pays" {
            // median 45.00, spread 10.00 at least, so 3.5 times that is 80.00
            unusual(8_000, taxis) shouldBe null
            unusual(8_001, taxis)?.usual shouldBe aed(4_500)
            unusual(13_950, taxis) shouldBe
                FindingDetails(amount = aed(13_950), usual = aed(4_500), times = 31, count = 8, basis = FindingBasis.person)
        }

        "with seven purchases it is too early, then the company is asked" {
            unusual(31_000, taxis.drop(1)) shouldBe null
            val company = List(40) { 5_000L + it * 10 }
            unusual(31_000, taxis.drop(1), company)?.basis shouldBe FindingBasis.company
            unusual(31_000, taxis, company)?.basis shouldBe FindingBasis.person
            unusual(31_000, null, company)?.count shouldBe 40
        }

        "one expensive trip does not move what is usual" {
            unusual(31_000, taxis.dropLast(1) + 900_000L)?.usual shouldBe aed(4_500)
        }

        "somebody who always pays the same may pay a little more" {
            val karak = List(30) { 500L }
            unusual(1_200, karak) shouldBe null
            unusual(4_000, karak) shouldBe null
            unusual(4_001, karak)?.times shouldBe 80
            val subscription = List(12) { 17_995L }
            unusual(17_995, subscription) shouldBe null
            unusual(27_000, subscription) shouldBe null
            unusual(35_990, subscription)?.times shouldBe 20
        }

        "nights and people are compared one by one" {
            val nights = List(10) { 60_000L + it * 1_000 }
            unusual(320_000, nights, code = CategoryCode.hotel, units = 5) shouldBe null
            val dear = unusual(700_000, nights, code = CategoryCode.hotel, units = 5)
            dear?.usual shouldBe aed(322_500)
            dear?.times shouldBe 22
        }

        "far below is never a finding, and neither is the usual itself" {
            checkAll(Arb.list(Arb.long(1, 10_000_000), 8..40)) { amounts ->
                val middle = Spread.of(amounts)!!.median
                unusual(maxOf(1, middle), amounts) shouldBe null
                unusual(1, amounts) shouldBe null
                // and whoever pays more than something unusual pays something unusual
                val high = amounts.max() * 3
                if (unusual(high, amounts) != null) (unusual(high * 2, amounts) != null) shouldBe true
            }
        }
    })
