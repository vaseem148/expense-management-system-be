package masroof.service.home

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus
import kotlinx.datetime.minusMonth
import kotlinx.datetime.yearMonth
import masroof.core.calendar.Dubai
import masroof.core.calendar.Quarter
import masroof.core.claim.ClaimState
import masroof.core.expense.Role
import masroof.service.admin.ActivityReader
import masroof.service.api.Budget
import masroof.service.api.CategorySpending
import masroof.service.api.DayTotal
import masroof.service.api.FieldProblemCode
import masroof.service.api.Home
import masroof.service.api.HomeFinance
import masroof.service.api.HomeMine
import masroof.service.api.MonthSummary
import masroof.service.api.SpendingScope
import masroof.service.api.Tally
import masroof.service.api.fils
import masroof.service.budget.DepartmentBudgets
import masroof.service.card.Cards
import masroof.service.claim.Approvals
import masroof.service.db.ClaimSumView
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PaymentClaimTable
import masroof.service.db.RepaymentOpenView
import masroof.service.db.SpendView
import masroof.service.expense.sight
import masroof.service.http.invalid
import masroof.service.payment.Dues
import masroof.service.session.Caller
import masroof.service.vat.VatReports
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ColumnSet
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * The numbers of the start page. Each of them is the sum of a list that the person can open, asked with the same conditions: a number that
 * does not lead to its list is worth nothing.
 */
internal class Homes(
    private val clock: Clock,
) {
    fun of(
        tx: JdbcTransaction,
        caller: Caller,
        wantedMonth: YearMonth?,
    ): Home {
        val today = Dubai.today(clock)
        val month = wantedMonth ?: today.yearMonth
        if (month > today.yearMonth) invalid("month", FieldProblemCode.in_future)
        return Home(
            mine = mine(caller, today),
            approvals = Approvals.numbers(caller.sight),
            finance = finance(tx, caller, today),
            month = spending(caller, month, today),
            budget = budget(caller, month),
            activity = ActivityReader().mine(tx, caller, MOST_ACTIVITY),
        )
    }

    private fun finance(
        tx: JdbcTransaction,
        caller: Caller,
        today: LocalDate,
    ): HomeFinance? {
        if (!caller.hasRole(Role.finance, Role.admin)) return null
        val payable = Dues.list(tx, caller.sight)
        val quarter = VatReports(clock).sums(caller, Quarter.of(today))
        return HomeFinance(
            // Only what this person can pay now: the total of that list leaves the others out as well.
            toPay = Tally(payable.items.filter { it.problem == null }.sumOf { it.claims.size }, payable.total),
            openCards = Cards(clock).open(caller, SpendingScope.company),
            quarter = quarter.quarter,
            vatReclaimed = quarter.reclaimed.total,
            vatMissing = quarter.evidenceMissing,
            vatReview = quarter.review,
        )
    }

    private fun budget(
        caller: Caller,
        month: YearMonth,
    ): Budget? =
        when (caller.role) {
            Role.employee -> null
            Role.manager -> DepartmentBudgets(clock).list(caller, month).items.single()
            Role.finance, Role.admin -> DepartmentBudgets(clock).list(caller, month).total
        }

    private fun mine(
        caller: Caller,
        today: LocalDate,
    ): HomeMine {
        val me = caller.id
        val claims = ClaimTable.join(ClaimSumView, JoinType.INNER, ClaimTable.id, ClaimSumView.claimId)

        fun claims(
            vararg states: ClaimState,
            sum: Column<Long> = ClaimSumView.totalFils,
        ) = tally(claims, ClaimTable.id, sum, (ClaimTable.ownerId eq me) and (ClaimTable.state inList states.asList()))
        return HomeMine(
            loose =
                tally(
                    ExpenseTable,
                    ExpenseTable.id,
                    ExpenseTable.amountFils,
                    (ExpenseTable.ownerId eq me) and ExpenseTable.claimId.isNull(),
                ),
            drafts = claims(ClaimState.draft),
            waiting = claims(ClaimState.submitted, ClaimState.finance_review),
            sentBack = claims(ClaimState.changes_requested),
            // What the person gets back, not what the claims are worth: company card spending in them is paid already.
            payable = claims(ClaimState.approved, ClaimState.in_payment, sum = ClaimSumView.payableFils),
            paid = paidSince(me, today.minus(DAYS_OF_PAID, DateTimeUnit.DAY)),
            cardsWithoutReceipt = Cards(clock).open(caller, SpendingScope.mine),
            owed =
                tally(
                    RepaymentOpenView,
                    RepaymentOpenView.repaymentId,
                    RepaymentOpenView.openFils,
                    (RepaymentOpenView.personId eq me) and (RepaymentOpenView.openFils greater 0L),
                ),
        )
    }

    private fun paidSince(
        me: Uuid,
        day: LocalDate,
    ): Tally =
        tally(
            PaymentClaimTable.join(PaymentBatchTable, JoinType.INNER, PaymentClaimTable.batchId, PaymentBatchTable.id),
            PaymentClaimTable.claimId,
            PaymentClaimTable.amountFils,
            (PaymentClaimTable.personId eq me) and (PaymentClaimTable.live eq true) and (PaymentBatchTable.paidOn greaterEq day),
        )

    /** With the fee of the bank, as the list of card payments adds them up. */
    private fun tally(
        from: ColumnSet,
        id: Column<Uuid>,
        fils: Column<Long>,
        which: Op<Boolean>,
    ): Tally {
        val count = id.count()
        val sum = fils.sum()
        val row = from.select(count, sum).where { which }.single()
        return Tally(row[count].toInt(), (row[sum] ?: 0L).fils())
    }

    // -------------------------------------------------------------------- the month

    /** A line of spending: from the own expenses, or from the view that budgets use as well. */
    private class Spent(
        val day: LocalDate,
        val categoryId: Uuid?,
        val fils: Long,
    )

    private fun spending(
        caller: Caller,
        month: YearMonth,
        today: LocalDate,
    ): MonthSummary {
        val scope =
            when (caller.role) {
                Role.employee -> SpendingScope.mine
                Role.manager -> SpendingScope.team
                Role.finance, Role.admin -> SpendingScope.company
            }
        val isRunning = month == today.yearMonth
        val lastDay = if (isRunning) today else month.lastDay
        val lines = spent(caller, scope, month.firstDay, lastDay)
        val before = month.minusMonth()
        // A month that is over is compared with a whole month, the running one with as many days of the one before.
        val sameDay = if (isRunning) minOf(today.day, before.numberOfDays) else before.numberOfDays
        val byDay = lines.groupingBy(Spent::day).fold(0L) { sum, line -> sum + line.fils }
        return MonthSummary(
            month = month,
            scope = scope,
            total = lines.sumOf(Spent::fils).fils(),
            previous =
                spent(
                    caller,
                    scope,
                    before.firstDay,
                    LocalDate(before.year, before.month, sameDay),
                ).sumOf(Spent::fils).fils(),
            categories =
                lines
                    .groupBy(Spent::categoryId)
                    .map { (category, those) -> CategorySpending(category, those.sumOf(Spent::fils).fils(), those.size) }
                    .sortedByDescending { it.total.amount },
            days = (month.firstDay..lastDay).map { DayTotal(it, (byDay[it] ?: 0L).fils()) },
        )
    }

    private fun spent(
        caller: Caller,
        scope: SpendingScope,
        from: LocalDate,
        to: LocalDate,
    ): List<Spent> =
        if (scope == SpendingScope.mine) {
            ExpenseTable
                .select(ExpenseTable.spentOn, ExpenseTable.categoryId, ExpenseTable.amountFils)
                .where { (ExpenseTable.ownerId eq caller.id) and ExpenseTable.spentOn.between(from, to) }
                .map { Spent(it[ExpenseTable.spentOn], it[ExpenseTable.categoryId], it[ExpenseTable.amountFils]) }
        } else {
            SpendView
                .select(SpendView.day, SpendView.categoryId, SpendView.amountFils)
                .where {
                    (SpendView.worldId inList caller.worlds) and SpendView.day.between(from, to) and
                        (if (scope == SpendingScope.team) SpendView.departmentId eq caller.departmentId else Op.TRUE)
                }.map { Spent(it[SpendView.day], it[SpendView.categoryId], it[SpendView.amountFils]) }
        }

    private companion object {
        const val DAYS_OF_PAID = 90
        const val MOST_ACTIVITY = 8
    }
}
