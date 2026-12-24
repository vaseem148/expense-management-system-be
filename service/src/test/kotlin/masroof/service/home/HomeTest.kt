package masroof.service.home

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import masroof.core.claim.ClaimAction
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.service.Categories
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.api.ActivityKind
import masroof.service.api.BudgetList
import masroof.service.api.CategorySpending
import masroof.service.api.ClaimSummary
import masroof.service.api.ExpenseSummary
import masroof.service.api.FieldProblemCode
import masroof.service.api.Home
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.Page
import masroof.service.api.PayableList
import masroof.service.api.ProblemCode
import masroof.service.api.QuarterList
import masroof.service.api.SpendingScope
import masroof.service.api.Tally
import masroof.service.api.TransactionPage
import masroof.service.card
import masroof.service.collects
import masroof.service.db.PersonTable
import masroof.service.does
import masroof.service.handsIn
import masroof.service.isFine
import masroof.service.large
import masroof.service.paid
import masroof.service.ride
import masroof.service.service
import masroof.service.shouldComplain
import masroof.service.spends
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update

class HomeTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "every number of the own things is the sum of the list behind it" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                karim.spends(ride(1_100))
                karim.spends(ride(1_200, shop = "Hala"))
                karim.collects(karim.spends(ride(1_300, shop = "Uber")))
                karim.handsIn(ride(1_400, shop = "Bolt"))
                val back = karim.handsIn(ride(1_500, shop = "Yango"))
                noura.does(ClaimAction.request_changes, back.id, "Why so far?").isFine()
                val approved =
                    karim.handsIn(
                        ride(1_600, shop = "Tram"),
                        ride(1_700, shop = "Metro", paidWith = PaidWith.company_card),
                    )
                noura.does(ClaimAction.approve, approved.id).isFine()

                val mine = karim.home().mine
                mine.loose shouldBe Tally(2, Money.aed(2_300))
                mine.drafts shouldBe Tally(1, Money.aed(1_300))
                mine.waiting shouldBe Tally(1, Money.aed(1_400))
                mine.sentBack shouldBe Tally(1, Money.aed(1_500))
                // What comes back to the person, without what the company's card has paid.
                mine.payable shouldBe Tally(1, Money.aed(1_600))
                mine.paid shouldBe Tally(0, Money.aed(0))
                mine.owed shouldBe Tally(0, Money.aed(0))

                karim.expenses("claimed=false") shouldBe mine.loose
                karim.claims("state=draft") shouldBe mine.drafts
                karim.claims("state=submitted") shouldBe mine.waiting
                karim.claims("state=changes_requested") shouldBe mine.sentBack
                karim.home().approvals.shouldBeNull()
                noura
                    .home()
                    .approvals
                    .shouldNotBeNull()
                    .waiting shouldBe Tally(1, Money.aed(1_400))
            }
        }

        "an administrator has an inbox only when somebody reports to them, and never the step of finance in it" {
            service(store) {
                val admin = visitor(Role.admin)
                val karim = admin.colleague(Role.employee)
                val claim = karim.handsIn(large(karim, 520_000))
                admin.home().approvals.shouldBeNull()
                store.write {
                    PersonTable.update(
                        { PersonTable.id eq karim.person.id },
                    ) { it[managerId] = admin.person.id }
                } shouldBe
                    1

                suspend fun waiting() =
                    admin
                        .home()
                        .approvals
                        .shouldNotBeNull()
                        .waiting
                waiting() shouldBe Tally(1, Money.aed(520_000))
                admin.does(ClaimAction.approve, claim.id).isFine()
                // Now it is finance's turn.
                waiting() shouldBe Tally(0, Money.aed(0))
                admin.does(ClaimAction.approve, claim.id).problem.code shouldBe ProblemCode.forbidden
            }
        }

        "the month of an employee is the own expenses, day by day until today" {
            service(store) {
                val karim = visitor(Role.employee)
                karim.spends(ride(1_000, on = "2026-12-01"))
                karim.spends(ride(2_000, on = "2026-12-24", shop = "Hala"))
                karim.spends(ride(500, on = "2026-12-24", shop = "Al Noor", categoryId = Categories.office))
                karim.spends(ride(300, on = "2026-11-24", shop = "Uber"))
                karim.spends(ride(700, on = "2026-11-25", shop = "Bolt"))
                val month = karim.home().month
                month.month shouldBe YearMonth(2026, 12)
                month.scope shouldBe SpendingScope.mine
                month.total shouldBe Money.aed(3_500)
                month.total shouldBe karim.expenses("from=2026-12-01&to=2026-12-31").total
                // November until the 24th, not all of it.
                month.previous shouldBe Money.aed(300)
                month.categories shouldContainExactly
                    listOf(
                        CategorySpending(Categories.taxi, Money.aed(3_000), 2),
                        CategorySpending(Categories.office, Money.aed(500), 1),
                    )
                month.days.size shouldBe 24
                month.days.first().total shouldBe Money.aed(1_000)
                month.days.last().let {
                    it.day shouldBe LocalDate(2026, 12, 24)
                    it.total shouldBe Money.aed(2_500)
                }
                month.days.sumOf { it.total.amount } shouldBe month.total.amount

                val november = karim.home("?month=2026-11").month
                november.total shouldBe Money.aed(1_000)
                november.days.size shouldBe 30
                november.previous shouldBe Money.aed(0)
                karim.get("/home?month=2027-01").shouldComplain("month", FieldProblemCode.in_future)
            }
        }

        "a manager sees the department, finance the company: from the day on which a claim is handed in" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                karim.spends(ride(900, shop = "Still loose"))
                karim.handsIn(ride(1_000))
                meera.handsIn(ride(2_000))
                noura.home().month.let {
                    it.scope shouldBe SpendingScope.team
                    it.total shouldBe Money.aed(1_000)
                }
                meera.home().month.let {
                    it.scope shouldBe SpendingScope.company
                    it.total shouldBe Money.aed(3_000)
                    it.categories.single().count shouldBe 2
                }
            }
        }
        "finance starts with what is to be paid, the cards and the VAT of the quarter, each as its own page says" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val claim = karim.handsIn(ride(2_100), ride(4_200, shop = "Al Noor", categoryId = Categories.office))
                noura.does(ClaimAction.approve, claim.id).isFine()
                paid(card(karim.id), Money.aed(6_300))
                paid(card(noura.id), Money.aed(1_700))

                val finance = meera.home().finance.shouldNotBeNull()
                finance.toPay shouldBe Tally(1, Money.aed(6_300))
                finance.toPay.total shouldBe meera.reads<PayableList>("/payments/ready").total
                finance.openCards shouldBe Tally(2, Money.aed(8_000))
                finance.openCards shouldBe meera.reads<TransactionPage>("/cards/transactions?scope=company").open
                val quarter = meera.reads<QuarterList>("/vat/quarters").items.first()
                finance.quarter shouldBe quarter.quarter
                finance.vatReclaimed shouldBe quarter.reclaimed.total
                finance.vatMissing shouldBe quarter.evidenceMissing
                // Paper from a shop, and no receipt to it.
                finance.vatMissing.count shouldBe 1
                finance.vatReview shouldBe quarter.review

                karim.home().mine.cardsWithoutReceipt shouldBe Tally(1, Money.aed(6_300))
                karim.home().finance.shouldBeNull()
                noura.home().finance.shouldBeNull()
            }
        }

        "the budget is the one of the own department, for finance the one of the whole company" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                karim.handsIn(ride(1_500))
                noura.home().budget.shouldNotBeNull() shouldBe noura.reads<BudgetList>("/budgets").items.single()
                meera.home().budget.shouldNotBeNull() shouldBe meera.reads<BudgetList>("/budgets").total
                karim.home().budget.shouldBeNull()
            }
        }

        "what happened lately with the own things, whoever did it" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn(ride(1_400, shop = "Careem"))
                noura.does(ClaimAction.approve, claim.id).isFine()
                val feed = karim.home().activity
                feed.map { it.kind } shouldContainExactly
                    listOf(ActivityKind.claim_approved, ActivityKind.claim_submitted, ActivityKind.expense_created)
                feed.map { it.by?.id } shouldContainExactly listOf(noura.id, karim.id, karim.id)
                feed.map { it.about } shouldContainExactly listOf(claim.title, claim.title, "Careem")
                feed.map { it.amount } shouldContainExactly List(3) { Money.aed(1_400) }
                feed.first().link shouldBe Link(LinkKind.claim, claim.id.toString())
                noura.home().activity shouldHaveSize 0
            }
        }
    })

private suspend inline fun <reified T> Visitor.reads(path: String): T = get(path).isFine().body()

private suspend fun Visitor.home(query: String = ""): Home = get("/home$query").isFine().body()

private suspend fun Visitor.expenses(query: String): Tally {
    val page = get("/expenses?limit=100&$query").isFine().body<Page<ExpenseSummary>>()
    return Tally(page.total, Money.aed(page.items.sumOf { it.amountAed.amount }))
}

private suspend fun Visitor.claims(query: String): Tally {
    val page = get("/claims?limit=100&$query").isFine().body<Page<ClaimSummary>>()
    return Tally(page.total, Money.aed(page.items.sumOf { it.total.amount }))
}
