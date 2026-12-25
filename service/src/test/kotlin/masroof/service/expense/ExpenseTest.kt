package masroof.service.expense

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimAction
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.rule.FindingCode
import masroof.service.Categories
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.api.Expense
import masroof.service.api.ExpenseCheck
import masroof.service.api.ExpenseSummary
import masroof.service.api.FieldProblemCode
import masroof.service.api.NewExpense
import masroof.service.api.Page
import masroof.service.api.ProblemCode
import masroof.service.api.TransactionDetail
import masroof.service.api.TransactionState
import masroof.service.card
import masroof.service.collects
import masroof.service.db.ExpenseTable
import masroof.service.does
import masroof.service.expense
import masroof.service.handsIn
import masroof.service.hasReceipt
import masroof.service.isFine
import masroof.service.paid
import masroof.service.ride
import masroof.service.service
import masroof.service.shouldComplain
import masroof.service.spends
import masroof.service.unchanged
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ExpenseTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "an expense comes back as it was typed, with what it is in dirhams" {
            service(store) {
                val karim = visitor(Role.employee)
                val wanted = ride(shop = "  Careem\n", purpose = "To the client ")
                val saved = karim.spends(wanted)
                saved.id shouldBe wanted.id
                saved.merchant shouldBe "Careem"
                saved.purpose shouldBe "To the client"
                saved.amountAed shouldBe Money.aed(4_200)
                saved.capturedAt shouldBe wanted.capturedAt
                saved.owner.id shouldBe karim.id
                saved.editable shouldBe true
                saved.claim.shouldBeNull()
                saved.findings.shouldBeEmpty()
                karim.expense(wanted.id) shouldBe saved
            }
        }

        "what was captured offline arrives once, however often the phone sends it" {
            service(store) {
                val karim = visitor(Role.employee)
                val wanted = ride()
                val key = Uuid.random()
                val first = karim.post("/expenses", wanted, key).isFine(201)
                // The answer was lost: the app sends the same request again.
                val again = karim.post("/expenses", wanted, key).isFine(201)
                again.text shouldBe first.text
                again.headers["Idempotency-Replayed"] shouldBe "true"
                // The app was installed again and has forgotten the key, but not the expense.
                karim.post("/expenses", wanted).isFine(200).body<Expense>() shouldBe first.body<Expense>()
                karim.post("/expenses", wanted.copy(merchant = "Uber"), key).problem.code shouldBe ProblemCode.key_reused
                karim.list().total shouldBe 1
            }
        }

        "nobody takes the id of somebody else's expense" {
            service(store) {
                val taken = visitor(Role.employee).spends()
                visitor(Role.employee).post("/expenses", ride(id = taken.id)).shouldComplain("id", FieldProblemCode.not_allowed)
            }
        }

        "the time at which it was captured stays, but a phone whose clock is wrong does not come from the future" {
            service(store) {
                val karim = visitor(Role.employee)
                val yesterday = Instant.parse("2026-12-23T19:30:00Z")
                karim.spends(ride(capturedAt = yesterday)).capturedAt shouldBe yesterday
                karim.spends(ride(capturedAt = clock.now() + 5.hours)).capturedAt shouldBe clock.now()
            }
        }

        "today is today in Dubai, not in London" {
            service(store) {
                val karim = visitor(Role.employee)
                karim.post("/expenses", ride(on = "2026-12-25")).shouldComplain("spentOn", FieldProblemCode.in_future)
                // 21:00 in London on Thursday is one o'clock on Friday morning in Dubai.
                clock.advance(13.hours)
                val fresh = visitor(Role.employee)
                fresh.spends(ride(on = "2026-12-25")).spentOn shouldBe LocalDate(2026, 12, 25)
                fresh.post("/expenses", ride(on = "2026-12-26")).shouldComplain("spentOn", FieldProblemCode.in_future)
            }
        }

        "foreign money keeps the rate of the day on the receipt" {
            service(store) {
                val karim = visitor(Role.employee)
                val saved = karim.spends(ride(fils = 1_000, currency = Currency.USD, on = "2026-12-18"))
                saved.amount shouldBe Money(1_000, Currency.USD)
                saved.rateMicro shouldBe 3_672_500
                saved.amountAed shouldBe Money.aed(3_673)

                val euro = karim.spends(ride(fils = 1_000, currency = Currency.EUR, on = "2026-12-18"))
                val renamed =
                    karim
                        .put(
                            "/expenses/${euro.id}",
                            euro.unchanged().copy(purpose = "Another purpose"),
                        ).body<Expense>()
                renamed.rateMicro shouldBe euro.rateMicro
                renamed.rateDay shouldBe euro.rateDay
                val moved =
                    karim
                        .put(
                            "/expenses/${euro.id}",
                            renamed.unchanged().copy(spentOn = LocalDate(2026, 11, 2)),
                        ).body<Expense>()
                moved.rateDay shouldBe LocalDate(2026, 11, 2)
                moved.amountAed shouldBe karim.checks(ride(fils = 1_000, currency = Currency.EUR, on = "2026-11-02")).amountAed
            }
        }

        "what cannot be is said at its field, and nothing is stored" {
            service(store) {
                val karim = visitor(Role.employee)
                val noCategory = Uuid.random()
                karim
                    .post(
                        "/expenses",
                        ride(categoryId = noCategory),
                    ).shouldComplain("categoryId", FieldProblemCode.does_not_exist)
                karim.post("/expenses", ride(on = "2014-12-31")).shouldComplain("spentOn", FieldProblemCode.too_small)
                karim
                    .post(
                        "/expenses",
                        ride(receiptId = Uuid.random()),
                    ).shouldComplain("receiptId", FieldProblemCode.does_not_exist)
                // A million dirhams is the most, whatever the currency.
                karim.post("/expenses", ride(fils = 100_000_001)).shouldComplain("amount.amount", FieldProblemCode.too_large)
                karim
                    .post(
                        "/expenses",
                        ride(fils = 30_000_000, currency = Currency.USD),
                    ).shouldComplain("amount.amount", FieldProblemCode.too_large)
                val twoWrong = karim.post("/expenses", ride(on = "2026-12-31", categoryId = noCategory)).problem
                twoWrong.errors.shouldNotBeNull().map { it.field } shouldContainExactlyInAnyOrder listOf("spentOn", "categoryId")
                karim.list().total shouldBe 0
                karim.spends(ride(fils = 100_000_000, receiptId = karim.hasReceipt())).amountAed shouldBe Money.aed(100_000_000)
            }
        }

        "every filter leaves something in and something out" {
            service(store) {
                val karim = visitor(Role.employee)
                val taxi = karim.spends(ride(fils = 4_200, on = "2026-12-01"))
                val pens =
                    karim.spends(
                        ride(fils = 3_100, on = "2026-12-10", shop = "Al Noor Stationery", categoryId = Categories.office),
                    )
                val onCard = karim.spends(ride(fils = 4_900, on = "2026-12-15", shop = "Hala", paidWith = PaidWith.company_card))
                val fine =
                    karim.spends(
                        ride(
                            fils = 4_000,
                            on = "2026-12-20",
                            shop = "Dubai Police",
                            categoryId = Categories.fine,
                            purpose = "50% off",
                        ),
                    )
                val claim = karim.collects(taxi)
                val all = listOf(fine, onCard, pens, taxi).map(Expense::id)

                karim.ids() shouldContainExactly all
                karim.ids("sort=oldest") shouldContainExactly all.reversed()
                karim.ids("sort=highest") shouldContainExactly listOf(onCard.id, taxi.id, fine.id, pens.id)
                karim.ids("claimed=true") shouldContainExactly listOf(taxi.id)
                karim.ids("claimed=false") shouldContainExactly all - taxi.id
                karim.ids("claimState=draft") shouldContainExactly listOf(taxi.id)
                karim.ids("claimState=submitted").shouldBeEmpty()
                karim.ids("categoryId=${Categories.office}") shouldContainExactly listOf(pens.id)
                karim.ids("departmentId=${karim.person.departmentId}") shouldContainExactly all
                karim.ids("departmentId=${Uuid.random()}").shouldBeEmpty()
                karim.ids("paidWith=company_card") shouldContainExactly listOf(onCard.id)
                karim.ids("paired=false") shouldContainExactly listOf(onCard.id)
                karim.ids("paired=true").shouldBeEmpty()
                karim.ids("finding=category_blocked") shouldContainExactly listOf(fine.id)
                karim.ids("finding=too_old").shouldBeEmpty()
                karim.ids("from=2026-12-10&to=2026-12-15") shouldContainExactly listOf(onCard.id, pens.id)
                karim.ids("q=noor") shouldContainExactly listOf(pens.id)
                // The title of the claim it lies in.
                claim.title shouldBe "Client visits, December"
                karim.ids("q=visits") shouldContainExactly listOf(taxi.id)
                // All words, in any column; and a percent sign is a percent sign.
                karim.ids("q=client%20hala") shouldContainExactly listOf(onCard.id)
                karim.ids("q=50%25") shouldContainExactly listOf(fine.id)
                karim.ids("q=_").shouldBeEmpty()
            }
        }

        "every expense stands on exactly one page" {
            service(store) {
                val karim = visitor(Role.employee)
                val saved = (1..5).map { karim.spends(ride(fils = 1_000L + it, shop = "Taxi $it")).id }
                val pages = (1..3).map { karim.list("page=$it&limit=2") }
                pages.map { it.items.size } shouldContainExactly listOf(2, 2, 1)
                pages.map { it.total }.toSet() shouldBe setOf(5)
                pages.flatMap { it.items }.map { it.id } shouldContainExactlyInAnyOrder saved
                karim.list("page=4&limit=2").let {
                    it.items.shouldBeEmpty()
                    it.total shouldBe 5
                }
                karim.list("q=nowhere").total shouldBe 0
            }
        }

        "whoever changes something has read what is there now" {
            service(store) {
                val karim = visitor(Role.employee)
                val first = karim.spends()
                val second =
                    karim
                        .put(
                            "/expenses/${first.id}",
                            first.unchanged().copy(merchant = "Uber"),
                        ).isFine()
                        .body<Expense>()
                second.version shouldBe 2
                val refused = karim.put("/expenses/${first.id}", first.unchanged().copy(merchant = "Bolt")).problem
                refused.code shouldBe ProblemCode.stale
                refused.details.shouldNotBeNull().version shouldBe 2
                karim.delete("/expenses/${first.id}?version=1").problem.code shouldBe ProblemCode.stale
                karim.expense(first.id).merchant shouldBe "Uber"
                karim.delete("/expenses/${first.id}?version=2").status shouldBe 204
                karim.get("/expenses/${first.id}").problem.code shouldBe ProblemCode.not_found
            }
        }

        "a check says the same as saving does, and stores nothing" {
            service(store) {
                val karim = visitor(Role.employee)
                val wanted = ride(fils = 6_000, categoryId = Categories.fine)
                val checked = karim.checks(wanted)
                checked.findings.map { it.code } shouldContainExactlyInAnyOrder
                    listOf(FindingCode.category_blocked, FindingCode.receipt_missing)
                karim.list().total shouldBe 0
                val saved = karim.spends(wanted)
                saved.findings shouldContainExactly checked.findings
                saved.amountAed shouldBe checked.amountAed
                saved.vat shouldBe checked.vat
                karim.post("/expenses/check", ride(on = "2027-01-01")).shouldComplain("spentOn", FieldProblemCode.in_future)
            }
        }

        "a receipt belongs to one expense, and the same picture twice is noticed until one of them is gone" {
            service(store) {
                val karim = visitor(Role.employee)
                val photo = karim.hasReceipt(print = "one photo")
                val lunch = karim.spends(ride(fils = 7_000, receiptId = photo))
                karim.post("/expenses", ride(receiptId = photo)).problem.code shouldBe ProblemCode.receipt_in_use

                val copy = karim.hasReceipt(print = "one photo")
                val again = karim.spends(ride(fils = 7_100, shop = "Another name", receiptId = copy))
                again.findings.map { it.code } shouldContain FindingCode.duplicate_receipt
                karim.expense(lunch.id).findings.shouldBeEmpty()

                karim.delete("/expenses/${lunch.id}?version=1").status shouldBe 204
                karim.expense(again.id).findings.shouldBeEmpty()
                // The receipt went with its expense.
                karim.post("/expenses", ride(receiptId = photo)).shouldComplain("receiptId", FieldProblemCode.does_not_exist)
            }
        }

        "an expense finds the card payment that came before it, and lets go of it when it goes" {
            service(store) {
                val karim = visitor(Role.employee)
                val payment = paid(card(karim.id), Money.aed(6_300), merchant = "CAREEM DUBAI AE", on = "2026-12-22")

                suspend fun state() =
                    karim
                        .get("/cards/transactions/$payment")
                        .isFine()
                        .body<TransactionDetail>()
                        .transaction.state
                state() shouldBe TransactionState.open
                val ride = karim.spends(ride(6_300, on = "2026-12-22", paidWith = PaidWith.company_card))
                ride.transactionId shouldBe payment
                state() shouldBe TransactionState.matched
                karim.delete("/expenses/${ride.id}?version=${ride.version}").status shouldBe 204
                state() shouldBe TransactionState.open
            }
        }

        "nobody uses the receipt of somebody else" {
            service(store) {
                val karim = visitor(Role.employee)
                val photo = karim.colleague(Role.finance).hasReceipt()
                karim.post("/expenses", ride(receiptId = photo)).shouldComplain("receiptId", FieldProblemCode.does_not_exist)
            }
        }

        "others see an expense when it has been handed in, and only those who are asked about it" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val loose = karim.spends(ride(shop = "Still loose"))
                val claim = karim.handsIn(ride(shop = "Handed in"))
                val handedIn = claim.expenses.single().id

                for (reader in listOf(noura, meera)) {
                    reader.get("/expenses/${loose.id}").problem.code shouldBe ProblemCode.not_found
                    reader.expense(handedIn).editable shouldBe false
                }
                noura.ids("scope=team") shouldContainExactly listOf(handedIn)
                meera.ids("scope=company") shouldContainExactly listOf(handedIn)
                noura.ids().shouldBeEmpty()

                // Lists of others are for those whose task it is.
                karim.get("/expenses?scope=team").problem.code shouldBe ProblemCode.forbidden
                karim.get("/expenses?scope=company").problem.code shouldBe ProblemCode.forbidden
                noura.get("/expenses?scope=company").problem.code shouldBe ProblemCode.forbidden
                meera.get("/expenses?scope=team").problem.code shouldBe ProblemCode.forbidden

                // Somebody else who came to the demo does not even learn that it exists.
                val stranger = visitor(Role.finance)
                stranger.get("/expenses/$handedIn").problem.code shouldBe ProblemCode.not_found
                stranger.ids("scope=company").shouldBeEmpty()
                stranger.put("/expenses/$handedIn", claim.expenses.single().unchanged()).problem.code shouldBe
                    ProblemCode.not_found
            }
        }

        "what was handed in is not changed any more, by nobody" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn()
                val expense = claim.expenses.single()
                val refused = karim.put("/expenses/${expense.id}", expense.unchanged().copy(merchant = "Uber")).problem
                refused.code shouldBe ProblemCode.wrong_state
                refused.details.shouldNotBeNull().state shouldBe "submitted"
                karim.delete("/expenses/${expense.id}?version=1").problem.code shouldBe ProblemCode.wrong_state
                noura.put("/expenses/${expense.id}", expense.unchanged()).problem.code shouldBe ProblemCode.forbidden
                noura.delete("/expenses/${expense.id}?version=1").problem.code shouldBe ProblemCode.forbidden

                karim.does(ClaimAction.withdraw, claim.id).isFine()
                karim
                    .put(
                        "/expenses/${expense.id}",
                        expense.unchanged().copy(merchant = "Uber"),
                    ).isFine()
                    .body<Expense>()
                    .merchant shouldBe
                    "Uber"
            }
        }

        "three hundred open expenses are enough for one person" {
            service(store) {
                val karim = visitor(Role.employee)
                val first = karim.spends()
                store.write { copy(first.id, times = 298) }
                karim.spends(ride(shop = "The last one"))
                karim.post("/expenses", ride(shop = "One more")).shouldComplain("id", FieldProblemCode.too_many)
            }
        }
    })

/** The same expense again and again, each time in another shop. */
private fun JdbcTransaction.copy(
    expenseId: Uuid,
    times: Int,
) {
    val rest = ExpenseTable.columns.map { it.name } - listOf("id", "merchant", "merchant_key")
    exec(
        "insert into expense (id, merchant, merchant_key, ${rest.joinToString()}) " +
            "select uuidv7(), 'Shop ' || n, 'shop ' || n, ${rest.joinToString()} from expense, generate_series(1, $times) n where id = '$expenseId'",
    )
}

private suspend fun Visitor.list(query: String = ""): Page<ExpenseSummary> = get("/expenses?$query").isFine().body()

private suspend fun Visitor.ids(query: String = ""): List<Uuid> = list(query).items.map { it.id }

private suspend fun Visitor.checks(expense: NewExpense): ExpenseCheck = post("/expenses/check", expense).isFine().body()
