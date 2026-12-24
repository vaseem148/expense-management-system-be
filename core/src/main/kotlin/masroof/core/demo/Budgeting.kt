package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlinx.datetime.plus
import masroof.core.money.Money

/** What the finance director has given to each department for each month. */
internal object Budgeting {
    /** For a usual month, in dirhams. */
    private val usual =
        mapOf(
            Team.strategy to 42_000,
            Team.technology to 14_000,
            Team.operations to 9_000,
            Team.business to 26_000,
            Team.people to 5_000,
            Team.finance to 6_000,
        )

    /** From the first month until two months ahead. */
    fun until(
        firstDay: LocalDate,
        today: LocalDate,
    ): List<DemoBudget> {
        val first = LocalDate(firstDay.year, firstDay.month, 1)
        val last = today.plus(2, DateTimeUnit.MONTH)
        return generateSequence(first) { it.plus(1, DateTimeUnit.MONTH) }
            .takeWhile { it <= last }
            .flatMap { month -> Team.entries.map { DemoBudget(it.id, month, amount(it, month)) } }
            .toList()
    }

    private fun amount(
        team: Team,
        month: LocalDate,
    ): Money {
        val percent =
            when (month.month.number) {
                7 -> 75
                8 -> 60
                10, 11 -> 125
                else -> 100
            }
        return Money.aed(usual.getValue(team) * percent / 100 / 500 * 500 * 100L)
    }
}
