package masroof.service.expense

import masroof.core.calendar.Holidays
import masroof.core.calendar.UaeHolidays
import masroof.core.rule.Rule
import masroof.core.rule.RuleBook
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.RuleTable
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

private val holidays = Holidays(UaeHolidays.list)

/** The rules that count in a world: those of the company, except where a visitor has changed a copy of the own. */
fun JdbcTransaction.rulesOf(worldId: Uuid): List<Rule> =
    RuleTable
        .selectAll()
        .where { RuleTable.worldId inList listOf(COMPANY_WORLD, worldId) }
        .groupBy { it[RuleTable.code] }
        .values
        .map { copies ->
            val row = copies.firstOrNull { it[RuleTable.worldId] == worldId } ?: copies.first()
            Rule(row[RuleTable.code], row[RuleTable.active], row[RuleTable.severity], row[RuleTable.settings])
        }

fun JdbcTransaction.ruleBookOf(worldId: Uuid): RuleBook = RuleBook(rulesOf(worldId), holidays)
