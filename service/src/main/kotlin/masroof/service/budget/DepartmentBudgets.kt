package masroof.service.budget

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plus
import kotlinx.datetime.yearMonth
import masroof.core.budget.Budgets
import masroof.core.calendar.Dubai
import masroof.core.expense.Role
import masroof.core.money.Currency
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.Budget
import masroof.service.api.BudgetDay
import masroof.service.api.BudgetDetail
import masroof.service.api.BudgetList
import masroof.service.api.BudgetMonth
import masroof.service.api.BudgetUpdate
import masroof.service.api.CategoryTotal
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.fils
import masroof.service.db.BudgetTable
import masroof.service.db.DepartmentTable
import masroof.service.db.SpendStage
import masroof.service.db.SpendView
import masroof.service.http.invalid
import masroof.service.http.refuse
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption.PostgreSQL.ForNoKeyUpdate
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * What the departments may spend, have spent and will have spent. Every sum comes from the view `spend`, where an expense and the card
 * payment that belongs to it are one line; so nothing is counted twice.
 */
class DepartmentBudgets(
    private val clock: Clock,
) {
    /** The own department for a manager, all of them for finance and administrators. */
    fun list(
        viewer: Caller,
        month: YearMonth?,
    ): BudgetList {
        val wanted = month ?: Dubai.today(clock).yearMonth
        val departments = departments(viewer)
        val months = wanted.withMonthsBefore(MONTHS_BACK)
        val spending = Spending.read(viewer, departments, months)
        val rows = rows(viewer, departments, listOf(wanted))
        return BudgetList(
            month = wanted,
            items = departments.map { budget(it, wanted, months, spending.of(it), rows[it to wanted]) },
            total = total(departments, wanted, months, spending, rows),
        )
    }

    fun detail(
        viewer: Caller,
        departmentId: Uuid,
        month: YearMonth,
    ): BudgetDetail {
        if (departmentId !in departments(viewer)) refuse(ProblemCode.not_found)
        val months = month.withMonthsBefore(MONTHS_BACK)
        val spending = Spending.read(viewer, listOf(departmentId), months)
        val rows = rows(viewer, listOf(departmentId), months)
        val lines = lines(viewer, departmentId, month)
        return BudgetDetail(
            budget = budget(departmentId, month, months, spending, rows[departmentId to month]),
            days = days(month, lines),
            months =
                months
                    .dropLast(
                        1,
                    ).map { BudgetMonth(it, spending.spent(it).fils(), rows[departmentId to it]?.fils?.fils()) },
            categories =
                lines
                    .groupBy(DayLine::categoryId)
                    .map { (category, its) -> CategoryTotal(category, its.sumOf(DayLine::fils).fils()) }
                    .sortedByDescending { it.total.amount },
        )
    }

    /**
     * Holds in the world of the caller. A visitor of the demo changes a copy, which from then on counts for them instead of the company's; its version
     * goes on from the one they have seen.
     */
    fun set(
        tx: JdbcTransaction,
        caller: Caller,
        departmentId: Uuid,
        month: YearMonth,
        wanted: BudgetUpdate,
    ): BudgetDetail {
        // Whoever comes second waits here and then sees another version.
        val code =
            DepartmentTable
                .select(DepartmentTable.code)
                .where { DepartmentTable.id eq departmentId }
                .forUpdate(ForNoKeyUpdate())
                .singleOrNull()
                ?.get(DepartmentTable.code) ?: refuse(ProblemCode.not_found)
        val months = if (wanted.andAfter) (0..MONTHS_AFTER).map { month.plus(it, DateTimeUnit.MONTH) } else listOf(month)
        val before = rows(caller, listOf(departmentId), months)
        val current = before[departmentId to month]?.version
        if (wanted.version != current) refuse(ProblemCode.stale, ProblemDetails(version = current))
        if (wanted.amount.currency != Currency.AED) invalid("amount.currency", FieldProblemCode.not_allowed)
        if (wanted.amount.amount > LARGEST_FILS) invalid("amount.amount", FieldProblemCode.too_large, LARGEST_FILS)
        for (each in months) {
            BudgetTable.upsert {
                it[BudgetTable.departmentId] = departmentId
                it[BudgetTable.month] = each.firstDay
                it[worldId] = caller.worldId
                it[amountFils] = wanted.amount.amount
                it[version] = (before[departmentId to each]?.version ?: 0) + 1
            }
        }
        ActivityLog.add(
            tx = tx,
            worldId = caller.worldId,
            kind = ActivityKind.budget_changed,
            at = clock.now(),
            by = caller.id,
            about = "$code $month",
            link = Link(LinkKind.department, departmentId.toString()),
            amount = wanted.amount,
        )
        return detail(caller, departmentId, month)
    }

    private fun departments(viewer: Caller): List<Uuid> =
        DepartmentTable
            .select(DepartmentTable.id)
            .where { if (viewer.role == Role.manager) DepartmentTable.id eq viewer.departmentId else Op.TRUE }
            .orderBy(DepartmentTable.position)
            .map { it[DepartmentTable.id] }

    /** Adds up what is shown. The forecast is one of its own: the ends of ranges do not add up. */
    private fun total(
        departments: List<Uuid>,
        month: YearMonth,
        months: List<YearMonth>,
        spending: Spending,
        rows: Map<Pair<Uuid, YearMonth>, Row>,
    ): Budget {
        val known = departments.mapNotNull { rows[it to month] }
        val sum = if (known.isEmpty()) null else Row(known.sumOf(Row::fils), version = null)
        return budget(null, month, months, spending, sum)
    }

    private fun budget(
        departmentId: Uuid?,
        month: YearMonth,
        months: List<YearMonth>,
        spending: Spending,
        row: Row?,
    ): Budget {
        val spent = spending.spent(month).fils()
        val committed = spending.committed(month).fils()
        val budget = row?.fils?.fils()
        val history = months.dropLast(1).filter(spending::beganBy)
        val forecast = Budgets.forecast(history.map(spending::asKnown), spending.asKnown(month), Dubai.today(clock))
        return Budget(
            departmentId = departmentId,
            month = month,
            budget = budget,
            spent = spent,
            committed = committed,
            left = budget?.let { it - spent - committed },
            usedPercent = Budgets.usedPercent(budget, spent, committed),
            outlook = Budgets.outlook(budget, spent, committed, forecast),
            forecast = forecast,
            version = row?.version,
        )
    }

    private data class Row(
        val fils: Long,
        val version: Int?,
    )

    /** The budgets that count for this person: the own copy where there is one. */
    private fun rows(
        viewer: Caller,
        departments: List<Uuid>,
        months: List<YearMonth>,
    ): Map<Pair<Uuid, YearMonth>, Row> =
        BudgetTable
            .selectAll()
            .where {
                (BudgetTable.worldId inList viewer.worlds) and (BudgetTable.departmentId inList departments) and
                    (BudgetTable.month greaterEq months.first().firstDay) and (BudgetTable.month lessEq months.last().firstDay)
            }.groupBy { it[BudgetTable.departmentId] to it[BudgetTable.month].yearMonth }
            .mapValues { (_, copies) ->
                val row = copies.maxBy { it[BudgetTable.worldId] == viewer.worldId }
                Row(row[BudgetTable.amountFils], row[BudgetTable.version])
            }

    private class DayLine(
        val day: LocalDate,
        val stage: SpendStage,
        val categoryId: Uuid?,
        val fils: Long,
    )

    private fun lines(
        viewer: Caller,
        departmentId: Uuid,
        month: YearMonth,
    ): List<DayLine> {
        val fils = SpendView.amountFils.sum()
        return SpendView
            .select(SpendView.day, SpendView.stage, SpendView.categoryId, fils)
            .where {
                (SpendView.worldId inList viewer.worlds) and (SpendView.departmentId eq departmentId) and
                    (SpendView.day greaterEq month.firstDay) and (SpendView.day lessEq month.lastDay)
            }.groupBy(SpendView.day, SpendView.stage, SpendView.categoryId)
            .map { DayLine(it[SpendView.day], it[SpendView.stage], it[SpendView.categoryId], it[fils] ?: 0) }
    }

    /** Added up day by day until today, so the last day shows the sums of the month. */
    private fun days(
        month: YearMonth,
        lines: List<DayLine>,
    ): List<BudgetDay> {
        val today = Dubai.today(clock)
        val last = minOf(today, month.lastDay)

        fun until(
            day: LocalDate,
            stage: SpendStage,
        ) = lines.filter { it.stage == stage && (it.day <= day || day == last) }.sumOf(DayLine::fils).fils()
        return generateSequence(month.firstDay) { it.plus(DatePeriod(days = 1)) }
            .takeWhile { it <= last }
            .map { BudgetDay(it, until(it, SpendStage.spent), until(it, SpendStage.committed)) }
            .toList()
    }

    companion object {
        /** A year of history: enough for a forecast that can be tested on it. */
        private const val MONTHS_BACK = 12
        private const val MONTHS_AFTER = 11

        /** A million dirhams. */
        private const val LARGEST_FILS = 100_000_000L
    }
}
