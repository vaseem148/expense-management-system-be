package masroof.service.expense

import masroof.core.expense.Role
import masroof.service.Part
import masroof.service.api.NewExpense
import masroof.service.api.ProblemCode
import masroof.service.api.SpendingScope
import masroof.service.db.Store
import masroof.service.http.Request
import masroof.service.http.created
import masroof.service.http.nothing
import masroof.service.http.ok
import masroof.service.http.refuse
import masroof.service.session.Caller
import org.koin.dsl.module

/** What people have spent: captured, changed, looked for. */
val expensePart =
    Part(
        module = module { single { Expenses(get(), get()) } },
        operations = { koin ->
            val store = koin.get<Store>()
            val expenses = koin.get<Expenses>()

            on("listExpenses") {
                val filter =
                    ExpenseFilter(
                        scope = scope(),
                        claimed = flag("claimed"),
                        claimState = choice("claimState"),
                        categoryId = uuid("categoryId"),
                        departmentId = uuid("departmentId"),
                        paidWith = choice("paidWith"),
                        paired = flag("paired"),
                        finding = choice("finding"),
                        from = day("from"),
                        to = day("to"),
                        words = text("q"),
                        sort = choice("sort") ?: ExpenseSort.newest,
                    )
                store.read { ok(ExpenseList.page(this, caller.sight, filter, page, limit)) }
            }
            on("createExpense") {
                val wanted = body<NewExpense>()
                once {
                    val saved = expenses.create(this, caller.sight, wanted)
                    if (saved.isNew) created(saved.expense) else ok(saved.expense)
                }
            }
            on("checkExpense") {
                val wanted = body<NewExpense>()
                store.read { ok(expenses.check(this, caller.sight, wanted)) }
            }
            on("getExpense") { store.read { ok(expenses.show(this, caller.sight, pathId)) } }
            on("updateExpense") { store.write { ok(expenses.update(this, caller.sight, pathId, body())) } }
            on("deleteExpense") {
                store.write { expenses.delete(this, caller.sight, pathId, number("version")!!) }
                nothing()
            }
        },
    )

internal val Caller.sight: Sight get() = Sight(id, worldId, role)

/** Whose things a list shows: `team` is for managers, `company` for finance and administrators. */
internal fun Request.scope(): SpendingScope {
    val wanted = choice<SpendingScope>("scope") ?: SpendingScope.mine
    val isAllowed =
        when (wanted) {
            SpendingScope.mine -> true
            SpendingScope.team -> caller.hasRole(Role.manager)
            SpendingScope.company -> caller.hasRole(Role.finance, Role.admin)
        }
    if (!isAllowed) refuse(ProblemCode.forbidden)
    return wanted
}
