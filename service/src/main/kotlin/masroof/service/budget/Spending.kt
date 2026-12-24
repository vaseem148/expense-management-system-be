package masroof.service.budget

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus
import kotlinx.datetime.yearMonth
import masroof.core.budget.SpendingMonth
import masroof.service.db.SpendStage
import masroof.service.db.SpendView
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** What departments spent in some months, by the day on which the company came to know of it. All sums of the budgets come from here. */
internal class Spending private constructor(
    private val lines: List<Line>,
) {
    private class Line(
        val departmentId: Uuid,
        val month: YearMonth,
        val knownOn: LocalDate,
        val stage: SpendStage,
        val fils: Long,
    )

    fun of(departmentId: Uuid): Spending = Spending(lines.filter { it.departmentId == departmentId })

    fun spent(month: YearMonth): Long = sum(month, SpendStage.spent)

    fun committed(month: YearMonth): Long = sum(month, SpendStage.committed)

    /**
     * The month as the forecast wants it: what was known on its first day, its second ... In front there is always room for 31 days, and
     * behind them stands what came in when the month was over; so nothing that came late ever looks as if it had been known in time.
     */
    fun asKnown(month: YearMonth): SpendingMonth {
        val perDay = LongArray(LONGEST_MONTH + 1)
        for (line in lines) {
            if (line.month != month) continue
            val index =
                when {
                    line.knownOn < month.firstDay -> 0
                    line.knownOn > month.lastDay -> LONGEST_MONTH
                    else -> line.knownOn.day - 1
                }
            perDay[index] += line.fils
        }
        return SpendingMonth(month, perDay.toList())
    }

    /** Whether anything is known of this month or an earlier one: a month in which nothing was spent is history, one before the company is not. */
    fun beganBy(month: YearMonth): Boolean = lines.any { it.month <= month }

    private fun sum(
        month: YearMonth,
        stage: SpendStage,
    ): Long = lines.filter { it.month == month && it.stage == stage }.sumOf(Line::fils)

    companion object {
        private const val LONGEST_MONTH = 31

        /** Of these departments, as far as this person sees the company, from the first of [months] to the last. */
        fun read(
            viewer: Caller,
            departments: Collection<Uuid>,
            months: List<YearMonth>,
        ): Spending {
            val fils = SpendView.amountFils.sum()
            return Spending(
                SpendView
                    .select(SpendView.departmentId, SpendView.month, SpendView.knownOn, SpendView.stage, fils)
                    .where {
                        (SpendView.worldId inList viewer.worlds) and (SpendView.departmentId inList departments) and
                            (SpendView.day greaterEq months.first().firstDay) and (SpendView.day lessEq months.last().lastDay)
                    }.groupBy(SpendView.departmentId, SpendView.month, SpendView.knownOn, SpendView.stage)
                    .map {
                        Line(
                            departmentId = it[SpendView.departmentId],
                            month = it[SpendView.month].yearMonth,
                            knownOn = it[SpendView.knownOn],
                            stage = it[SpendView.stage],
                            fils = it[fils] ?: 0,
                        )
                    },
            )
        }
    }
}

/** This many months until this one, the oldest first. */
internal fun YearMonth.withMonthsBefore(count: Int): List<YearMonth> = (count downTo 0).map { minus(it, DateTimeUnit.MONTH) }
