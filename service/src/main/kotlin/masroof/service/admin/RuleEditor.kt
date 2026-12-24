package masroof.service.admin

import masroof.core.calendar.Dubai
import masroof.core.money.Money
import masroof.core.rule.RuleCode
import masroof.core.rule.RuleSettings
import masroof.service.account.personRefs
import masroof.service.api.ActivityKind
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.RuleList
import masroof.service.api.RuleUpdate
import masroof.service.api.RuleView
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.CategoryTable
import masroof.service.db.PersonTable
import masroof.service.db.RuleTable
import masroof.service.db.lockPeople
import masroof.service.expense.Findings
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption.PostgreSQL.ForNoKeyUpdate
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import kotlin.time.Clock

/** The rules of the company. Everybody reads them, because everybody meets them; an administrator changes them. */
class RuleEditor(
    private val clock: Clock,
) {
    fun list(
        tx: JdbcTransaction,
        viewer: Caller,
    ): RuleList {
        val rows = RuleTable.selectAll().where { RuleTable.worldId inList viewer.worlds }.toList()
        val visible = rows.groupBy { it[RuleTable.code] }.values.map { it.visibleTo(viewer) }
        val names = tx.personRefs(visible.mapNotNull { it[RuleTable.updatedBy] })
        return RuleList(
            visible.sortedBy { it[RuleTable.code].ordinal }.map {
                RuleView(
                    code = it[RuleTable.code],
                    active = it[RuleTable.active],
                    severity = it[RuleTable.severity],
                    settings = it[RuleTable.settings],
                    version = it[RuleTable.version],
                    updatedAt = it[RuleTable.updatedAt],
                    updatedBy = it[RuleTable.updatedBy]?.let(names::get),
                )
            },
        )
    }

    /**
     * Holds in the world of the caller: a visitor of the demo changes a copy, which from then on counts for them. What people still have in
     * their hands is checked again at once; a claim that waits is checked when somebody opens or decides it.
     */
    fun update(
        tx: JdbcTransaction,
        caller: Caller,
        code: RuleCode,
        wanted: RuleUpdate,
    ): RuleView {
        val people = PersonTable.select(PersonTable.id).where { PersonTable.worldId eq caller.worldId }.map { it[PersonTable.id] }
        tx.lockPeople(people)
        // The company's own row is always there; whoever changes this rule at the same moment waits here, whatever their world.
        RuleTable
            .selectAll()
            .where { (RuleTable.code eq code) and (RuleTable.worldId eq COMPANY_WORLD) }
            .forUpdate(ForNoKeyUpdate())
            .forEach { _ -> }
        val current =
            RuleTable
                .selectAll()
                .where { (RuleTable.code eq code) and (RuleTable.worldId inList caller.worlds) }
                .toList()
                .visibleTo(caller)
        checkVersion(wanted.version, current[RuleTable.version])
        val problems = problems(code, wanted.settings)
        if (problems.isNotEmpty()) invalid(problems)
        val now = clock.now()
        RuleTable.upsert {
            it[RuleTable.code] = code
            it[worldId] = caller.worldId
            it[active] = wanted.active
            it[severity] = wanted.severity
            it[settings] = wanted.settings
            it[version] = wanted.version + 1
            it[updatedAt] = now
            it[updatedBy] = caller.id
        }
        ActivityLog.add(
            tx = tx,
            worldId = caller.worldId,
            kind = ActivityKind.rule_changed,
            at = now,
            by = caller.id,
            about = code.name,
            link = Link(LinkKind.rule, code.name),
        )
        val today = Dubai.today(clock)
        people.forEach { Findings(tx, it).recheck(today) }
        return list(tx, caller).items.single { it.code == code }
    }

    private fun List<ResultRow>.visibleTo(viewer: Caller): ResultRow = maxBy { it[RuleTable.worldId] == viewer.worldId }

    private fun problems(
        code: RuleCode,
        settings: RuleSettings,
    ): List<FieldProblem> {
        val categories = CategoryTable.select(CategoryTable.id).map { it[CategoryTable.id] }.toSet()
        val wrong = settings.problems(code, categories).map { FieldProblem(it.field, FieldProblemCode.valueOf(it.code)) }
        val sums =
            listOf("settings.above" to settings.above) +
                settings.limits.orEmpty().mapIndexed { index, it -> "settings.limits[$index].limit" to it.limit }
        return wrong +
            sums.filter { (_, sum) -> sum != null && sum.amount > HIGHEST.amount }.map { (field, _) -> tooLarge(field) }
    }

    private fun tooLarge(field: String) = FieldProblem("$field.amount", FieldProblemCode.too_large, HIGHEST.amount)

    private companion object {
        /** A million dirhams: more than any expense may cost. */
        val HIGHEST = Money.aed(100_000_000)
    }
}
