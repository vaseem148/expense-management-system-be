package masroof.service.budget

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import masroof.core.budget.Outlook
import masroof.core.claim.ClaimState
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.service.Department
import masroof.service.Kind
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.Budget
import masroof.service.api.BudgetDetail
import masroof.service.api.BudgetList
import masroof.service.api.BudgetUpdate
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.TransactionAction
import masroof.service.card
import masroof.service.card.act
import masroof.service.claimed
import masroof.service.colleagueOfAll
import masroof.service.db.ActivityTable
import masroof.service.db.BudgetTable
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.ClaimTable
import masroof.service.emptyWorlds
import masroof.service.paid
import masroof.service.service
import masroof.service.spent
import masroof.service.usd
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

private suspend fun Visitor.budgets(month: String = "2026-12"): BudgetList = get("/budgets?month=$month").body()

private suspend fun Visitor.budget(
    department: Department = Department.strategy,
    month: String = "2026-12",
): BudgetDetail = get("/budgets/${department.id}/$month").body()

private suspend fun Visitor.set(
    amount: Money,
    version: Int?,
    department: Department = Department.strategy,
    month: String = "2026-12",
    andAfter: Boolean = false,
) = put("/budgets/${department.id}/$month", BudgetUpdate(amount, andAfter, version))

private fun BudgetList.of(department: Department): Budget = items.single { it.departmentId == department.id }

private suspend fun ServiceScope.companyBudget(
    department: Department,
    month: String,
    amount: Money,
) = store.write {
    BudgetTable.insert {
        it[departmentId] = department.id
        it[BudgetTable.month] = LocalDate.parse("$month-01")
        it[worldId] = COMPANY_WORLD
        it[amountFils] = amount.amount
    }
}

class DepartmentBudgetsTest :
    StringSpec({
        "every line counts once, whatever it is paid with: added up by hand" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee)
                    val card = card(karim.id)
                    // Card payments count from the day the bank reports them, with their fee: 371.20 + 7.42 + 184.00 + 90.00
                    paid(
                        card,
                        usd("100.00"),
                        merchant = "CLOUDNEST.IO",
                        billed = aed("371.20"),
                        fee = aed("7.42"),
                        on = "2026-12-05",
                    )
                    paid(card, aed("184.00"), on = "2026-12-10")
                    paid(card, aed("90.00"), merchant = "MARINA GRID HTL", on = "2026-12-12")
                    // The receipt of the second one, approved as well: the same money, not a second time.
                    claimed(
                        spent(karim.id, aed("184.00"), on = "2026-12-10", kind = Kind.travel_meal),
                        state = ClaimState.approved,
                    )
                    // A receipt for the card whose payment has not come in yet: the bank will tell.
                    claimed(spent(karim.id, aed("33.00"), merchant = "Elsewhere", on = "2026-12-11"), state = ClaimState.approved)
                    // Private shopping is owed, not spent.
                    karim.act(paid(card, aed("60.00"), merchant = "SHOE STORE", on = "2026-12-14"), TransactionAction.private)

                    // Own money: 50.00 approved, 20.00 paid out, 70.00 handed in, the rest is nobody's business yet or was refused.
                    suspend fun own(
                        amount: String,
                        state: ClaimState?,
                        on: String = "2026-12-15",
                    ) {
                        val expense =
                            spent(
                                karim.id,
                                aed(amount),
                                merchant = "Shop $amount",
                                on = on,
                                paidWith = PaidWith.own_money,
                                kind = Kind.office,
                            )
                        if (state != null) claimed(expense, state = state)
                    }
                    own("50.00", ClaimState.approved)
                    own("20.00", ClaimState.closed)
                    own("70.00", ClaimState.finance_review)
                    own("1.00", null)
                    own("2.00", ClaimState.draft)
                    own("3.00", ClaimState.changes_requested)
                    own("4.00", ClaimState.rejected)
                    own("5.00", ClaimState.approved, on = "2026-11-30")

                    val shown = meera.budgets().of(Department.strategy)
                    shown.spent shouldBe aed("722.62")
                    shown.committed shouldBe aed("70.00")
                    shown.budget.shouldBeNull()
                    shown.outlook shouldBe Outlook.no_budget
                    meera.budgets().total.spent shouldBe aed("722.62")
                    meera.budgets("2026-11").total.spent shouldBe aed("5.00")

                    val detail = meera.budget()
                    detail.budget shouldBe shown
                    detail.categories.sumOf { it.total.amount } shouldBe aed("792.62").amount
                    detail.categories.single { it.categoryId == Kind.travel_meal.id }.total shouldBe aed("184.00")
                    detail.categories.single { it.categoryId == Kind.office.id }.total shouldBe aed("140.00")
                    detail.categories.single { it.categoryId == null }.total shouldBe aed("468.62")
                    detail.categories.map { it.total.amount } shouldBe
                        detail.categories.map { it.total.amount }.sortedDescending()
                    detail.days.size shouldBe 24
                    detail.days.last().day shouldBe LocalDate(2026, 12, 24)
                    detail.days.last().spent shouldBe shown.spent
                    detail.days.last().committed shouldBe shown.committed
                    detail.days[3].spent shouldBe aed("0")
                    detail.days[4].spent shouldBe aed("378.62")
                    detail.days[9].spent shouldBe aed("562.62")
                    detail.months.size shouldBe 12
                    detail.months.last().month shouldBe YearMonth(2026, 11)
                    detail.months.last().spent shouldBe aed("5.00")
                    meera
                        .budget(month = "2026-11")
                        .days
                        .last()
                        .spent shouldBe aed("5.00")
                    meera.budget(month = "2027-01").days.shouldBeEmpty()
                }
            }
        }

        "a manager sees their department, finance all of them, an employee none" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val karim = visitor(Role.employee)
                    val noura = karim.colleague(Role.manager)
                    paid(card(karim.id), aed("100.00"))
                    paid(card(colleagueOfAll(department = Department.technology)), aed("40.00"))
                    noura.budgets().items.map { it.departmentId } shouldContainExactly listOf(Department.strategy.id)
                    noura.budgets().total.spent shouldBe aed("100.00")
                    noura.get("/budgets/${Department.technology.id}/2026-12").problem.code shouldBe ProblemCode.not_found
                    noura.set(aed("9.00"), null).problem.code shouldBe ProblemCode.forbidden
                    karim.get("/budgets").problem.code shouldBe ProblemCode.forbidden
                    karim.get("/budgets/${Department.strategy.id}/2026-12").problem.code shouldBe ProblemCode.forbidden
                    nobody.get("/budgets").problem.code shouldBe ProblemCode.signed_out

                    val meera = karim.colleague(Role.finance)
                    meera.budgets().items.size shouldBe 6
                    meera.budgets().total.spent shouldBe aed("140.00")
                    meera.get("/budgets/${Uuid.random()}/2026-12").problem.code shouldBe ProblemCode.not_found
                    // Another visitor sees the shared company and nothing of these.
                    visitor(Role.finance).budgets().total.spent shouldBe aed("40.00")
                }
            }
        }

        "a budget is set for one month or for a year, and in the demo only for oneself" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    companyBudget(Department.strategy, "2026-12", aed("1000.00"))
                    companyBudget(Department.strategy, "2027-01", aed("1200.00"))
                    companyBudget(Department.technology, "2026-12", aed("500.00"))
                    val meera = visitor(Role.finance)
                    paid(card(meera.colleague(Role.employee).id), aed("450.00"))
                    val before = meera.budgets()
                    before.of(Department.strategy).budget shouldBe aed("1000.00")
                    before.of(Department.strategy).left shouldBe aed("550.00")
                    before.of(Department.strategy).usedPercent shouldBe 45
                    before.of(Department.strategy).outlook shouldBe Outlook.fine
                    before.of(Department.strategy).version shouldBe 1
                    before.total.budget shouldBe aed("1500.00")
                    before.total.version.shouldBeNull()

                    val after = meera.set(aed("400.00"), 1).body<BudgetDetail>().budget
                    after.budget shouldBe aed("400.00")
                    after.left shouldBe aed("-50.00")
                    after.outlook shouldBe Outlook.over
                    after.version shouldBe 2
                    meera.budgets("2027-01").of(Department.strategy).budget shouldBe aed("1200.00")
                    meera
                        .set(aed("600.00"), 1)
                        .problem.details
                        ?.version shouldBe 2
                    meera.set(aed("600.00"), null).problem.code shouldBe ProblemCode.stale

                    meera.set(aed("2000.00"), 2, andAfter = true).status shouldBe 200
                    for (month in listOf("2026-12", "2027-01", "2027-06", "2027-11")) {
                        meera.budgets(month).of(Department.strategy).budget shouldBe aed("2000.00")
                    }
                    meera
                        .budgets("2027-12")
                        .of(Department.strategy)
                        .budget
                        .shouldBeNull()
                    meera
                        .set(aed("80.00"), null, Department.people)
                        .body<BudgetDetail>()
                        .budget.version shouldBe 1

                    val other = visitor(Role.finance)
                    other.budgets().of(Department.strategy).budget shouldBe aed("1000.00")
                    other
                        .budgets("2027-06")
                        .of(Department.strategy)
                        .budget
                        .shouldBeNull()
                    val told = store.read { ActivityTable.selectAll().map { it[ActivityTable.about] } }.filter { "2026" in it }
                    told shouldContainExactly listOf("STR 2026-12", "STR 2026-12", "PPL 2026-12")
                }
            }
        }

        "a budget that cannot be is refused" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val meera = visitor(Role.finance)
                    meera.set(usd("9.00"), null).problem.errors shouldBe
                        listOf(FieldProblem("amount.currency", FieldProblemCode.not_allowed))
                    meera.set(aed("1000000.01"), null).problem.errors shouldBe
                        listOf(FieldProblem("amount.amount", FieldProblemCode.too_large, 100_000_000))
                    meera.set(aed("0"), null).problem.code shouldBe ProblemCode.invalid
                    meera.set(aed("9.00"), 3).problem.code shouldBe ProblemCode.stale
                    meera.put("/budgets/${Uuid.random()}/2026-12", BudgetUpdate(aed("9.00"), false, null)).problem.code shouldBe
                        ProblemCode.not_found
                    meera.get("/budgets/${Department.strategy.id}/2026-13").problem.code shouldBe ProblemCode.invalid
                }
            }
        }

        "two people who set the same budget at the same moment: one of them reads it again" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val meera = visitor(Role.finance)
                    val tomas = meera.colleague(Role.admin)
                    val replies =
                        coroutineScope {
                            listOf(async { meera.set(aed("10.00"), null) }, async { tomas.set(aed("20.00"), null) }).awaitAll()
                        }
                    replies.map { it.status } shouldContainExactlyInAnyOrder listOf(200, 409)
                }
            }
        }

        "the forecast knows only what was known at the time" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee)
                    val card = card(karim.id)
                    // Nine months, each with 100 on the 5th by card and 50 on the 28th; and 30 of own money on the 10th, handed in when the month was over.
                    for (month in 3..11) {
                        val two = month.toString().padStart(2, '0')
                        paid(card, aed("100.00"), merchant = "RENT $month", on = "2026-$two-05")
                        paid(card, aed("50.00"), merchant = "LATE $month", on = "2026-$two-28", postedOn = "2026-$two-28")
                        val late =
                            spent(
                                karim.id,
                                aed("30.00"),
                                merchant = "Shop $month",
                                on = "2026-$two-10",
                                paidWith = PaidWith.own_money,
                            )
                        val claim = claimed(late, state = ClaimState.approved)
                        store.write {
                            ClaimTable.update({ ClaimTable.id eq claim }) {
                                it[submittedAt] =
                                    kotlin.time.Instant.parse("2026-${(month + 1).toString().padStart(2, '0')}-03T08:00:00Z")
                            }
                        }
                    }
                    paid(card, aed("100.00"), merchant = "RENT 12", on = "2026-12-05")
                    val shown = meera.budgets().of(Department.strategy)
                    shown.spent shouldBe aed("100.00")
                    val forecast = shown.forecast.shouldNotBeNull()
                    // Known until the 24th: 100. What always came after the 24th: 50 by card and 30 that were handed in late.
                    forecast.likely shouldBe aed("180.00")
                    forecast.low shouldBe aed("180.00")
                    forecast.high shouldBe aed("180.00")
                    forecast.tested shouldBe 4
                    forecast.inside shouldBe 4
                    meera.budget().budget.forecast shouldBe forecast
                    meera.budgets().total.forecast shouldBe forecast
                    // A month that is over has no forecast, and a department without a history has none.
                    meera
                        .budgets("2026-11")
                        .of(Department.strategy)
                        .forecast
                        .shouldBeNull()
                    meera
                        .budgets()
                        .of(Department.technology)
                        .forecast
                        .shouldBeNull()
                }
            }
        }
    })
