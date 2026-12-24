package masroof.service.budget

import kotlinx.datetime.YearMonth
import masroof.service.Part
import masroof.service.api.BudgetUpdate
import masroof.service.db.Store
import masroof.service.http.Request
import masroof.service.http.ok
import org.koin.dsl.module
import kotlin.uuid.Uuid

/** What departments may spend, have spent, and where the month will end. */
val budgetPart =
    Part(
        module = module { single { DepartmentBudgets(get()) } },
        operations = { koin ->
            val store = koin.get<Store>()
            val budgets = koin.get<DepartmentBudgets>()

            on("listBudgets") { ok(store.read { budgets.list(caller, month("month")) }) }
            on("getBudget") { ok(store.read { budgets.detail(caller, department, monthInPath) }) }
            on("setBudget") {
                val wanted = body<BudgetUpdate>()
                ok(store.write { budgets.set(this, caller, department, monthInPath, wanted) })
            }
        },
    )

private val Request.department: Uuid get() = Uuid.parse(path("departmentId"))

private val Request.monthInPath: YearMonth get() = YearMonth.parse(path("month"))
