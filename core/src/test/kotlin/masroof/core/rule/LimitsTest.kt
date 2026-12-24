package masroof.core.rule

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import masroof.core.calendar.UaeHolidays
import masroof.core.category
import masroof.core.claim.ClaimState
import masroof.core.companyRuleBook
import masroof.core.companyRules
import masroof.core.day
import masroof.core.expense
import masroof.core.expense.CategoryCode
import masroof.core.expense.Grade
import masroof.core.handedIn
import masroof.core.id
import masroof.core.mei
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Money.Companion.aed
import masroof.core.priya

class LimitsTest :
    StringSpec({
        fun hotel(
            fils: Long,
            nights: Int = 2,
        ) = expense(merchant = "Creekside Suites", code = CategoryCode.hotel, fils = fils, units = nights)

        "two nights may cost twice the limit, and not one fils more" {
            findings(hotel(160_000)).shouldBeEmpty()
            findings(hotel(160_001)) shouldBe
                listOf(
                    Finding(
                        FindingCode.over_limit,
                        Severity.warn,
                        FindingDetails(
                            amount = aed(160_001),
                            limit = aed(160_000),
                            over = aed(1),
                            limitEach = aed(80_000),
                            units = 2,
                            per = LimitPer.night,
                            grade = Grade.consultant,
                        ),
                    ),
                )
        }

        "a grade with a limit of its own has that one, the others the common one" {
            details(FindingCode.over_limit, hotel(230_000), spender = priya.copy(grade = Grade.principal))?.limitEach shouldBe
                aed(110_000)
            details(FindingCode.over_limit, hotel(230_000), spender = priya.copy(grade = Grade.partner)) shouldBe null
            details(FindingCode.over_limit, hotel(230_000), spender = mei.copy(id = priya.id))?.limitEach shouldBe aed(80_000)
        }

        "a meal is counted per person at the table" {
            val lunch = expense(merchant = "Saffron Table", code = CategoryCode.client_meal, fils = 48_000, units = 4)
            findings(lunch).shouldBeEmpty()
            val dearer = details(FindingCode.over_limit, lunch.copy(amountAed = aed(48_100)))
            dearer?.over shouldBe aed(100)
            dearer?.units shouldBe 4
            dearer?.per shouldBe LimitPer.person
        }

        "what counts are the dirhams" {
            val inDollars = hotel(0).copy(amount = Money(50_000, Currency.USD), amountAed = aed(183_625))
            details(FindingCode.over_limit, inDollars)?.over shouldBe aed(23_625)
        }

        "a limit per day adds up the day; the ride that passes it gets the finding, not the ones before" {
            val rides = listOf(expense(1, fils = 10_000), expense(2, fils = 15_000), expense(3, fils = 1))
            val answer = companyRuleBook.check(rides, priya, day("2026-12-24"))
            answer.getValue(id(1)).shouldBeEmpty()
            answer.getValue(id(2)).shouldBeEmpty()
            answer.getValue(id(3)).single().details shouldBe
                FindingDetails(
                    amount = aed(25_001),
                    limit = aed(25_000),
                    over = aed(1),
                    limitEach = aed(25_000),
                    units = 1,
                    per = LimitPer.day,
                    grade = Grade.consultant,
                )
        }

        "the day is added up over all claims, without other days, other people, other categories and what was rejected" {
            val ride = expense(9, fils = 10_000)

            fun with(vararg others: masroof.core.expense.ExpenseFacts) =
                details(FindingCode.over_limit, ride, Elsewhere(expenses = others.toList()))
            with(expense(1, fils = 20_000, claim = handedIn("2026-12-22")))?.amount shouldBe aed(30_000)
            with(expense(1, fils = 20_000, spentOn = "2026-12-20")) shouldBe null
            with(expense(1, fils = 20_000, owner = mei)) shouldBe null
            with(expense(1, fils = 20_000, code = CategoryCode.fuel_parking)) shouldBe null
            with(expense(1, fils = 20_000, claim = handedIn("2026-12-22", state = ClaimState.rejected))) shouldBe null
        }

        "one laptop in two bills: together they pass the limit for one purchase" {
            val first =
                expense(1, merchant = "Byte and Bolt LLC", code = CategoryCode.equipment, fils = 350_000, spentOn = "2026-12-21")
            val second =
                expense(2, merchant = "BYTE AND BOLT", code = CategoryCode.equipment, fils = 300_000, spentOn = "2026-12-22")
            val answer = companyRuleBook.check(listOf(first, second), priya, day("2026-12-24"))
            answer.getValue(id(1)).shouldBeEmpty()
            answer.getValue(id(2)) shouldBe
                listOf(
                    Finding(
                        FindingCode.split_purchase,
                        Severity.warn,
                        FindingDetails(
                            count = 2,
                            total = aed(650_000),
                            limit = aed(600_000),
                            days = 2,
                            others = listOf(OtherExpense.of(first)),
                        ),
                    ),
                )
        }

        "it is no split: at the limit, two days later, at another shop, or when one part has its own finding" {
            val first = expense(1, merchant = "Byte and Bolt", code = CategoryCode.equipment, fils = 350_000)

            fun second(
                fils: Long = 300_000,
                on: String = "2026-12-21",
                merchant: String = "Byte and Bolt",
            ) = details(
                FindingCode.split_purchase,
                expense(2, merchant = merchant, code = CategoryCode.equipment, fils = fils, spentOn = on),
                Elsewhere(listOf(first)),
            )
            second(fils = 250_001)?.total shouldBe aed(600_001)
            second(fils = 250_000) shouldBe null
            second(on = "2026-12-22")?.days shouldBe 2
            second(on = "2026-12-23") shouldBe null
            second(merchant = "Voltline Electronics") shouldBe null
            second(fils = 600_001) shouldBe null
        }

        "of three days in a row only two belong together, the ones with the most" {
            fun part(
                number: Int,
                on: String,
                fils: Long,
            ) = expense(number, merchant = "Byte and Bolt", code = CategoryCode.equipment, fils = fils, spentOn = on)
            val before = listOf(part(1, "2026-12-21", 500_000), part(2, "2026-12-22", 200_000), part(3, "2026-12-22", 50_000))
            val found = details(FindingCode.split_purchase, part(4, "2026-12-23", 400_000), Elsewhere(before))
            found?.count shouldBe 3
            found?.total shouldBe aed(650_000)
            found?.others?.map(OtherExpense::expenseId) shouldBe listOf(id(2), id(3))
        }

        "a dinner for four on two bills is one dinner, two lunches on two days are two" {
            val limit = 48_000L
            val first = expense(1, merchant = "Saffron Table", code = CategoryCode.client_meal, fils = 30_000, units = 4)
            val second = expense(2, merchant = "Saffron Table", code = CategoryCode.client_meal, fils = 25_000, units = 4)
            val found = details(FindingCode.split_purchase, second, Elsewhere(listOf(first)))
            found?.limit shouldBe aed(limit)
            found?.total shouldBe aed(55_000)
            details(FindingCode.split_purchase, second.copy(spentOn = day("2026-12-22")), Elsewhere(listOf(first))) shouldBe null
        }

        "the same taxi company twice on one day is no split, also when somebody sets a limit for one ride" {
            val perRide = CategoryLimit(category(CategoryCode.taxi).id, null, LimitPer.expense, aed(6_000))
            val book =
                RuleBook(
                    companyRules.map {
                        if (it.code ==
                            RuleCode.over_limit
                        ) {
                            it.copy(settings = RuleSettings(limits = listOf(perRide)))
                        } else {
                            it
                        }
                    },
                    UaeHolidays.calendar,
                )
            val rides = listOf(expense(1, fils = 3_850), expense(2, fils = 4_200))
            book
                .check(rides, priya, day("2026-12-24"))
                .values
                .flatten()
                .shouldBeEmpty()
        }
    })
