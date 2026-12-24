package masroof.core.rule

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.plus
import masroof.core.claim.ClaimState
import masroof.core.companyRuleBook
import masroof.core.day
import masroof.core.expense
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.ReceiptFacts
import masroof.core.handedIn
import masroof.core.id
import masroof.core.invoice
import masroof.core.mei
import masroof.core.money.Money.Companion.aed
import masroof.core.picture
import masroof.core.priya

class DuplicatesTest :
    StringSpec({
        fun duplicate(
            expense: ExpenseFacts,
            vararg others: ExpenseFacts,
        ): Finding? = findings(expense, Elsewhere(others.toList())).firstOrNull { it.code == FindingCode.duplicate_receipt }

        fun basis(
            expense: ExpenseFacts,
            vararg others: ExpenseFacts,
        ) = duplicate(expense, *others)?.details?.basis

        "the same file is the same receipt, whatever was typed and however long ago" {
            val file = ReceiptFacts(id(601), fileHash = "same bytes")
            val first = expense(1, receipt = file, spentOn = "2025-12-20", claim = handedIn("2025-12-22"))
            val again = expense(2, receipt = file.copy(id = id(602)), merchant = "Somewhere else", fils = 9_999)
            duplicate(again, first) shouldBe
                Finding(
                    FindingCode.duplicate_receipt,
                    Severity.stop,
                    FindingDetails(basis = FindingBasis.same_file, other = OtherExpense.of(first)),
                )
        }

        "the finding stands at the later one, never at both" {
            val file = ReceiptFacts(id(601), fileHash = "same bytes")
            val first = expense(1, receipt = file)
            val second = expense(2, receipt = file)
            duplicate(first, second) shouldBe null
            duplicate(second, first)?.details?.other?.expenseId shouldBe id(1)
            // what was handed in came first, also when it was written down later
            val handedIn = second.copy(claim = handedIn("2026-12-22"))
            duplicate(first, handedIn)?.details?.other?.expenseId shouldBe id(2)
            duplicate(handedIn, first) shouldBe null
        }

        "a receipt of a colleague counts when it was handed in, and only what is on the receipt counts" {
            val file = ReceiptFacts(id(601), fileHash = "same bytes")
            val hers = expense(1, owner = mei, receipt = file, claim = handedIn("2026-12-22"))
            basis(expense(2, receipt = file), hers) shouldBe FindingBasis.same_file
            basis(expense(2, receipt = file), hers.copy(claim = null)) shouldBe null
            // two colleagues at the same table with the same lunch
            basis(expense(2), hers.copy(receipt = ReceiptFacts(id(699), "her own photo"))) shouldBe null
        }

        "somebody else's receipt is not shown to those who may not see it" {
            val file = ReceiptFacts(id(601), fileHash = "same bytes")
            val hers = expense(1, owner = mei, receipt = file, claim = handedIn("2026-12-22"))
            val finding = duplicate(expense(2, receipt = file), hers)!!
            val forPriya = finding.seenBy { it == priya.id }
            forPriya.details shouldBe FindingDetails(basis = FindingBasis.same_file, otherPerson = true)
            val forFinance = finding.seenBy { true }
            forFinance.details.other shouldBe OtherExpense.of(hers).copy(ownerId = null)
            forFinance.details.otherPerson shouldBe null
        }

        "the same photo, saved smaller, is the same receipt" {
            val photo = "f0e1d2c3b4a5968778695a4b3c2d1e0f".repeat(2)
            val nearly = photo.replaceRange(0, 2, "f3") // 2 of 256 bits
            val first = expense(1, receipt = picture(photo))
            basis(expense(2, receipt = picture(nearly), spentOn = "2026-12-22"), first) shouldBe FindingBasis.same_picture
            // ten bits of 256 still count, eleven do not
            basis(expense(2, receipt = picture(photo.replaceRange(0, 3, "0f0")), spentOn = "2026-12-22"), first) shouldBe null
            basis(expense(2, receipt = picture("0" + photo.drop(1)), spentOn = "2026-12-22"), first) shouldBe
                FindingBasis.same_picture
        }

        "two receipts that only look alike are two: other number, or other day and other amount" {
            val look = "f0e1d2c3b4a59687".repeat(4)
            val first = expense(1, receipt = picture(look), invoice = invoice("T-1001"))
            basis(expense(2, receipt = picture(look), invoice = invoice("T-1002"), spentOn = "2026-12-22"), first) shouldBe null
            basis(expense(2, receipt = picture(look), fils = 4_000, spentOn = "2026-12-22"), first) shouldBe null
            // hashes that were made in two ways say nothing about each other
            basis(expense(2, receipt = picture("f0e1d2c3b4a59687"), spentOn = "2026-12-22"), first) shouldBe null
        }

        "the same invoice number of the same supplier" {
            val first = expense(1, merchant = "Creekside Suites", invoice = invoice("CS-20418"), fils = 189_000)
            val again = expense(2, merchant = "Creekside Suites LLC", invoice = invoice("cs 20418"), fils = 189_000)
            basis(again, first) shouldBe FindingBasis.same_invoice
            // the TRN says who it is, more than the name
            basis(again.copy(merchant = "CS Hospitality"), first) shouldBe FindingBasis.same_invoice
            basis(again.copy(invoice = invoice("CS-20418", trn = "100518273600003")), first) shouldBe FindingBasis.same_purchase
            basis(again.copy(invoice = invoice("CS-20418", trn = "")), first) shouldBe FindingBasis.same_invoice
            basis(again.copy(merchant = "Harbour Hotel", invoice = invoice("CS-20418", trn = "")), first) shouldBe null
        }

        "a till that begins at 1 every morning gives the same number again" {
            val first = expense(1, invoice = invoice("0045"), fils = 3_850)
            basis(expense(2, invoice = invoice("0045"), fils = 4_200, spentOn = "2026-12-22"), first) shouldBe null
            basis(expense(2, invoice = invoice("0045"), fils = 3_850, spentOn = "2026-12-28"), first) shouldBe
                FindingBasis.same_invoice
            basis(expense(2, invoice = invoice("0045"), fils = 3_850, spentOn = "2026-12-29"), first) shouldBe null
            basis(expense(2, invoice = invoice("45"), fils = 4_200), first.copy(invoice = invoice("45"))) shouldBe null
        }

        "the same shop, day and amount is a question, not a proof: it never stops" {
            val first = expense(1, receipt = null)
            val again = duplicate(expense(2, receipt = null), first)
            again?.details?.basis shouldBe FindingBasis.same_purchase
            again?.severity shouldBe Severity.warn
            basis(expense(2, spentOn = "2026-12-22"), first) shouldBe null
            basis(expense(2, fils = 3_851), first) shouldBe null
            basis(expense(2, merchant = "Desert Cab"), first) shouldBe null
        }

        "two receipts with two numbers are two purchases, on the same day for the same amount too" {
            basis(expense(2, invoice = invoice("K-1002")), expense(1, invoice = invoice("K-1001"))) shouldBe null
        }

        "it looks back as far as the setting says" {
            val first = expense(1, invoice = invoice("CS-20418"), spentOn = "2026-06-27")
            val again = expense(2, invoice = invoice("CS-20418"), spentOn = "2026-06-28")
            basis(again, first) shouldBe FindingBasis.same_invoice
            basis(again.copy(spentOn = day("2026-06-27")), first.copy(spentOn = day("2026-06-26"))) shouldBe null
        }

        "what was rejected may come again, with a sentence" {
            val file = ReceiptFacts(id(601), fileHash = "same bytes")
            val rejected = expense(1, receipt = file, claim = handedIn("2026-12-22", state = ClaimState.rejected))
            duplicate(expense(2, receipt = file), rejected)?.severity shouldBe Severity.warn
        }

        "the daily karak is no duplicate" {
            val karaks =
                (0..13).map { n ->
                    expense(
                        number = n + 1,
                        merchant = "Karak House",
                        code = CategoryCode.team_event,
                        fils = 500,
                        spentOn = day("2026-12-07").plus(n, DateTimeUnit.DAY).toString(),
                        receipt = null,
                    )
                }
            companyRuleBook
                .check(karaks, priya, day("2026-12-24"))
                .values
                .flatten()
                .filter { it.code != FindingCode.closed_day }
                .shouldBeEmpty()
        }

        "the same taxi twice on one day with two amounts is no duplicate" {
            companyRuleBook
                .check(listOf(expense(1, fils = 3_850), expense(2, fils = 4_100)), priya, day("2026-12-24"))
                .values
                .flatten()
                .shouldBeEmpty()
        }

        "a subscription is paid every month, with a new number, without one, or with the number of the customer" {
            listOf<(Int) -> String>({ "INV-20${it}7" }, { "" }, { "4471-8820" }).forEach { number ->
                val months =
                    (1..6).map { month ->
                        expense(
                            number = month,
                            merchant = "CloudNest Hosting",
                            code = CategoryCode.software,
                            fils = 17_995,
                            spentOn = "2026-${(month + 6).toString().padStart(2, '0')}-14",
                            invoice = invoice(number(month)),
                            claim = if (month == 6) null else handedIn("2026-${(month + 6).toString().padStart(2, '0')}-20"),
                        )
                    }
                duplicate(months.last(), *months.dropLast(1).toTypedArray()) shouldBe null
            }
        }

        "of two that are the same exactly one gets the finding, in whatever order they come" {
            val pairs =
                arbitrary { source ->
                    val random = source.random

                    fun one(number: Int) =
                        expense(
                            number = number,
                            spentOn = day("2026-12-01").plus(random.nextInt(3), DateTimeUnit.DAY).toString(),
                            fils = listOf(500L, 3_850L).random(random),
                            receipt = ReceiptFacts(id(600), fileHash = listOf("a", "b").random(random)),
                            claim = if (random.nextBoolean()) handedIn("2026-12-${10 + random.nextInt(5)}") else null,
                        )
                    (1..6).map(::one)
                }
            checkAll(300, pairs) { expenses ->
                val answer = companyRuleBook.check(expenses, priya, day("2026-12-24"))
                val flagged = answer.filterValues { list -> list.any { it.code == FindingCode.duplicate_receipt } }.keys
                // of every file exactly one is the first, and only the first has no finding of this kind for its file
                expenses.groupBy { it.receipt!!.fileHash }.values.forEach { same ->
                    same.count { expense ->
                        answer.getValue(expense.id).none { it.details.basis == FindingBasis.same_file }
                    } shouldBe 1
                }
                companyRuleBook
                    .check(expenses.shuffled(), priya, day("2026-12-24"))
                    .filterValues { list -> list.any { it.code == FindingCode.duplicate_receipt } }
                    .keys shouldBe flagged
            }
        }
    })
