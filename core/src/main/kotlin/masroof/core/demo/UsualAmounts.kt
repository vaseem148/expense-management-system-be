package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import masroof.core.calendar.Dubai
import masroof.core.expense.ExpenseFacts
import masroof.core.rule.Spread
import masroof.core.rule.Usual
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What things cost in the twelve months before a day, learned from the claims in the order in which they were handed in. */
internal class UsualAmounts {
    private class Seen(
        val person: Uuid,
        val at: Instant,
        val perUnit: Long,
    )

    private val byCategory = HashMap<Uuid, MutableList<Seen>>()

    fun add(
        member: Member,
        facts: ExpenseFacts,
        at: Instant,
    ) {
        val category = facts.category ?: return
        byCategory.getOrPut(category.id, ::mutableListOf) += Seen(member.id, at, Spread.perUnit(facts))
    }

    fun on(
        day: LocalDate,
        member: Member,
    ): Map<Uuid, Usual> {
        val since = Dubai.startOf(day.minus(12, DateTimeUnit.MONTH))
        return byCategory.mapValues { (_, all) ->
            val recent = all.filter { it.at >= since }
            Usual(Spread.of(recent.filter { it.person == member.id }.map(Seen::perUnit)), Spread.of(recent.map(Seen::perUnit)))
        }
    }
}
