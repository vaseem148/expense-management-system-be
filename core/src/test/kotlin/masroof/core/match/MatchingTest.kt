package masroof.core.match

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import masroof.core.day
import masroof.core.expense
import masroof.core.expense.CategoryCode
import masroof.core.expense.PaidWith
import masroof.core.id
import masroof.core.mei
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Money.Companion.aed
import masroof.core.payment
import masroof.core.rule.Elsewhere
import masroof.core.rule.FindingCode
import masroof.core.rule.FindingDetails
import masroof.core.rule.details

class MatchingTest :
    StringSpec({
        "names as banks write them" {
            fun same(
                bank: String,
                receipt: String,
            ) = withClue("$bank / $receipt: ${NameLikeness.of(bank, receipt)}") {
                NameLikeness.of(bank, receipt) shouldBeGreaterThanOrEqual
                    NameLikeness.SAME
            }

            fun similar(
                bank: String,
                receipt: String,
            ) = withClue("$bank / $receipt: ${NameLikeness.of(bank, receipt)}") {
                NameLikeness.of(bank, receipt) shouldBeGreaterThanOrEqual
                    NameLikeness.SIMILAR
            }

            fun other(
                bank: String,
                receipt: String,
            ) = withClue("$bank / $receipt: ${NameLikeness.of(bank, receipt)}") {
                NameLikeness.of(bank, receipt) shouldBeLessThan
                    NameLikeness.SIMILAR
            }

            same("MARINA GRID HTL DXB", "Marina Grid Hotel")
            same("SQ *KARAK HOUSE", "Karak House")
            same("CLOUDNEST", "Cloud Nest")
            same("SAFFRON TABLE RESTAU", "Saffron Table Restaurant LLC")
            same("HARBOUR GRILL DUBAI", "Harbour Grill")
            similar("AMZN MKTP AE", "Amazon Marketplace")
            similar("FALCON WINGS", "Falcon Wings Airlines")
            similar("SAFRON TABLE", "Saffron Table Restaurant")
            similar("BYTE N BOLT ELEC", "Byte and Bolt Electronics")
            other("HARBOUR MINIMART", "Harbour Grill")
            other("DESERT CAB", "City Hop Taxi")
            other("GULF RETAIL HOLDING", "Desk and Paper")
            other("", "Karak House")
            // the same both ways
            NameLikeness.of("MARINA GRID HTL DXB", "Marina Grid Hotel") shouldBe
                NameLikeness.of("Marina Grid Hotel", "MARINA GRID HTL DXB")
        }

        "the same amount on the same day at the same shop: a hundred points, and sure" {
            Matching.assign(listOf(payment()), listOf(expense(paidWith = PaidWith.company_card))) shouldBe
                listOf(
                    Match(
                        paymentId = id(801),
                        expenseId = id(1),
                        score = 100,
                        sure = true,
                        reasons =
                            listOf(
                                MatchReason(MatchReasonCode.same_amount),
                                MatchReason(MatchReasonCode.same_day),
                                MatchReason(MatchReasonCode.same_merchant),
                            ),
                    ),
                )
        }

        "a tip is suggested, never pinned by itself" {
            val lunch = expense(merchant = "Harbour Grill", code = CategoryCode.client_meal, fils = 21_000, units = 2)
            val match = Matching.assign(listOf(payment(merchant = "HARBOUR GRILL DUBAI", fils = 23_100)), listOf(lunch)).single()
            match.score shouldBe 78
            match.sure shouldBe false
            match.reasons.first() shouldBe MatchReason(MatchReasonCode.tip, difference = aed(2_100), percent = 10)
            // nobody tips a printer
            val printer = lunch.copy(category = masroof.core.category(CategoryCode.office))
            Matching.compare(payment(merchant = "HARBOUR GRILL", fils = 23_100), printer)!!.reasons.first() shouldBe
                MatchReason(MatchReasonCode.amount_differs, difference = aed(2_100))
            // and less than the receipt says is no tip
            Matching
                .compare(payment(merchant = "HARBOUR GRILL", fils = 18_900), lunch)!!
                .reasons
                .first()
                .code shouldBe
                MatchReasonCode.amount_differs
        }

        "a bill in euros that the bank took in dirhams fits after the exchange, up to four percent" {
            val hotel =
                expense(
                    merchant = "Hotel Am Markt",
                    code = CategoryCode.hotel,
                    amount = Money(20_000, Currency.EUR),
                    amountAed = aed(85_746),
                )

            fun billed(fils: Long) =
                Matching
                    .compare(
                        payment(merchant = "HOTEL AM MARKT", amount = aed(fils), billed = aed(fils)),
                        hotel,
                    )!!
                    .reasons
                    .first()
            billed(87_461) shouldBe MatchReason(MatchReasonCode.currency_gap, difference = aed(1_715))
            billed(89_175).code shouldBe MatchReasonCode.currency_gap
            billed(89_300).code shouldBe MatchReasonCode.amount_differs
            // the same euros on both sides need no rate at all
            val inEuros = payment(merchant = "HOTEL AM MARKT", amount = Money(20_000, Currency.EUR), billed = aed(87_461))
            Matching.assign(listOf(inEuros), listOf(hotel)).single().sure shouldBe true
        }

        "days cost points: three are still sure, four are not, eleven are too many" {
            fun after(days: Int) =
                Matching
                    .assign(
                        listOf(payment(on = day("2026-12-01").plus(days, DateTimeUnit.DAY).toString())),
                        listOf(expense(spentOn = "2026-12-01")),
                    ).singleOrNull()
            after(3)?.sure shouldBe true
            after(3)?.reasons?.get(1) shouldBe MatchReason(MatchReasonCode.days_apart, days = 3)
            after(4)?.sure shouldBe false
            after(10)?.score shouldBe 50
            after(11) shouldBe null
        }

        "another name with the same amount and day is worth a question, not more" {
            val match = Matching.assign(listOf(payment(merchant = "GULF RETAIL HOLDING")), listOf(expense())).single()
            match.sure shouldBe false
            match.reasons.last().code shouldBe MatchReasonCode.other_merchant
        }

        "all at once: the payment that has only one possibility gets it" {
            // the first payment would like the first receipt best, but the second payment has nothing else
            val payments = listOf(payment(801, on = "2026-12-21"), payment(802, on = "2026-12-14"))
            val receipts = listOf(expense(1, spentOn = "2026-12-20"), expense(2, spentOn = "2026-12-23"))
            Matching.assign(payments, receipts).associate { it.paymentId to it.expenseId } shouldBe
                mapOf(id(801) to id(2), id(802) to id(1))
        }

        "a daily karak finds its own day" {
            val payments = (0..6).map { payment(801 + it, merchant = "SQ *KARAK HOUSE", on = "2026-12-${14 + it}", fils = 500) }
            val receipts = (0..6).map { expense(1 + it, merchant = "Karak House", spentOn = "2026-12-${14 + it}", fils = 500) }
            val matches = Matching.assign(payments, receipts.shuffled())
            matches.map { it.paymentId to it.expenseId } shouldBe (0..6).map { id(801 + it) to id(1 + it) }
            matches.all(Match::sure) shouldBe true
        }

        "two that are exactly alike: somebody has to look, and is told so" {
            val receipts = listOf(expense(1), expense(2))
            val match = Matching.assign(listOf(payment()), receipts).single()
            match.sure shouldBe false
            match.score shouldBe 100
            match.reasons.last() shouldBe MatchReason(MatchReasonCode.another_candidate, percent = 100)
        }

        "a pair that somebody has refused never comes back, and the others are assigned without it" {
            val refused = setOf(id(801) to id(1))
            Matching.assign(listOf(payment()), listOf(expense(1)), refused).shouldBeEmpty()
            Matching.assign(listOf(payment()), listOf(expense(1), expense(2)), refused).single().expenseId shouldBe id(2)
            Matching.candidates(payment(), listOf(expense(1), expense(2)), refused).map(Match::expenseId) shouldBe listOf(id(2))
        }

        "the card of one person never pays the receipt of another" {
            Matching.assign(listOf(payment(holder = mei)), listOf(expense())).shouldBeEmpty()
            Matching.compare(payment(holder = mei), expense()) shouldBe null
        }

        "candidates come best first, at most five" {
            val receipts = (1..8).map { expense(it, spentOn = "2026-12-${10 + it}") }
            val found = Matching.candidates(payment(on = "2026-12-15"), receipts)
            found.size shouldBe 5
            found.first().expenseId shouldBe id(5)
            found.map(Match::score) shouldBe found.map(Match::score).sortedDescending()
        }

        "whatever comes in: one to one, and the same pairs in any order" {
            val scenes =
                arbitrary { source ->
                    val random = source.random
                    val names = listOf("Karak House", "City Hop Taxi", "Harbour Grill")
                    val payments =
                        (0..<random.nextInt(0, 9)).map {
                            payment(
                                801 + it,
                                names.random(random).uppercase(),
                                "2026-12-${10 + random.nextInt(9)}",
                                listOf(500L, 550, 3_850).random(random),
                            )
                        }
                    val receipts =
                        (0..<random.nextInt(0, 9)).map {
                            expense(
                                1 + it,
                                merchant = names.random(random),
                                spentOn = "2026-12-${10 + random.nextInt(9)}",
                                fils = listOf(500L, 3_850).random(random),
                            )
                        }
                    payments to receipts
                }
            checkAll(300, scenes) { (payments, receipts) ->
                val matches = Matching.assign(payments, receipts)
                matches.map(Match::paymentId).toSet().size shouldBe matches.size
                matches.map(Match::expenseId).toSet().size shouldBe matches.size
                Matching.assign(payments.shuffled(), receipts.shuffled()) shouldBe matches
                // a sure pair stays the only sensible one when the other sure ones are taken out
                matches.filter(Match::sure).forEach { sure ->
                    val rest = matches.filter { it.sure && it != sure }
                    val again =
                        Matching.assign(
                            payments.filter { p -> rest.none { it.paymentId == p.id } },
                            receipts.filter { e -> rest.none { it.expenseId == e.id } },
                        )
                    again.first { it.paymentId == sure.paymentId }.expenseId shouldBe sure.expenseId
                }
            }
        }

        "own money for something that the company card has paid" {
            val taxi = expense(number = 1)
            details(FindingCode.paid_by_card, taxi, Elsewhere(payments = listOf(payment()))) shouldBe
                FindingDetails(transactionId = id(801), day = day("2026-12-21"), amount = aed(3_850))
            // not when it was the card anyway, when the payment has its receipt, when it was private, or too far away
            details(
                FindingCode.paid_by_card,
                taxi.copy(paidWith = PaidWith.company_card),
                Elsewhere(payments = listOf(payment())),
            ) shouldBe
                null
            details(FindingCode.paid_by_card, taxi, Elsewhere(payments = listOf(payment(expenseId = id(7))))) shouldBe null
            details(FindingCode.paid_by_card, taxi, Elsewhere(payments = listOf(payment(isPrivate = true)))) shouldBe null
            details(FindingCode.paid_by_card, taxi, Elsewhere(payments = listOf(payment(on = "2026-12-17")))) shouldBe
                FindingDetails(transactionId = id(801), day = day("2026-12-17"), amount = aed(3_850))
            details(FindingCode.paid_by_card, taxi, Elsewhere(payments = listOf(payment(on = "2026-12-16")))) shouldBe null
            details(FindingCode.paid_by_card, taxi, Elsewhere(payments = listOf(payment(fils = 9_900)))) shouldBe null
        }

        "one karak with the card and one with own money on the next day: only the card payment without a receipt is looked at" {
            val monday =
                expense(1, merchant = "Karak House", spentOn = "2026-12-21", fils = 500, paidWith = PaidWith.company_card)
            val tuesday = expense(2, merchant = "Karak House", spentOn = "2026-12-22", fils = 500)
            val card = payment(merchant = "SQ *KARAK HOUSE", on = "2026-12-21", fils = 500)
            details(FindingCode.paid_by_card, tuesday, Elsewhere(expenses = listOf(monday), payments = listOf(card))) shouldBe
                null
        }
    })
