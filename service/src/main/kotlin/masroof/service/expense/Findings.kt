package masroof.service.expense

import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimState
import masroof.core.expense.ExpenseFacts
import masroof.core.rule.Finding
import masroof.core.rule.Spender
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.FindingTable
import masroof.service.db.PersonTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/**
 * Asks the rules about the things of one person, and keeps the answer. The findings in the table are what lists and sums show. They are made
 * new
 *
 * - for everything that is still in the hands of the person, whenever one of these things changes ([recheck]): a receipt that was deleted
 *   must not leave "the same receipt twice" behind at the other one;
 * - for a claim that was handed in, at the moment of a decision ([checkAndKeep]).
 */
class Findings(
    private val tx: JdbcTransaction,
    private val ownerId: Uuid,
) {
    private val owner = PersonTable.select(PersonTable.grade, PersonTable.worldId).where { PersonTable.id eq ownerId }.single()
    private val worldId = owner[PersonTable.worldId]
    private val spender = Spender(ownerId, owner[PersonTable.grade])
    private val rules = tx.ruleBookOf(worldId)

    /** What the rules say about these expenses, which are one claim. Writes nothing. */
    fun check(
        claim: List<ExpenseFacts>,
        asOf: LocalDate,
    ): Map<Uuid, List<Finding>> = checkAll(listOf(claim), asOf)

    /** The same, and keeps it. */
    fun checkAndKeep(
        claim: List<ExpenseFacts>,
        asOf: LocalDate,
    ): Map<Uuid, List<Finding>> = check(claim, asOf).also(::keep)

    /** Everything that this person can still change: each claim by itself, each loose expense by itself. The caller has locked the person. */
    fun recheck(today: LocalDate) {
        val (loose, claimed) = ExpenseRows.facts(tx, withOwner(ownerId).ids()).partition { it.claim == null }
        keep(checkAll(loose.map(::listOf) + claimed.groupBy { it.claim!!.claimId }.values, today))
    }

    private fun checkAll(
        claims: List<List<ExpenseFacts>>,
        asOf: LocalDate,
    ): Map<Uuid, List<Finding>> {
        val all = claims.flatten()
        if (all.isEmpty()) return emptyMap()
        val worlds = listOf(COMPANY_WORLD, worldId).distinct()
        val around = Surroundings(tx, ownerId, worlds, all, rules.looksBackTo(all, asOf), asOf)
        return buildMap { claims.forEach { putAll(rules.check(it, spender, asOf, around.of(it))) } }
    }

    /** Writes only what is different, so that asking twice costs nothing. */
    private fun keep(findings: Map<Uuid, List<Finding>>) {
        val before = tx.findings(findings.keys)
        val changed = findings.filter { (id, now) -> before[id].orEmpty() != now }
        if (changed.isEmpty()) return
        FindingTable.deleteWhere { FindingTable.expenseId inList changed.keys }
        val rows = changed.flatMap { (id, list) -> list.mapIndexed { position, finding -> Triple(id, position, finding) } }
        FindingTable.batchInsert(rows, shouldReturnGeneratedValues = false) { (id, position, finding) ->
            this[FindingTable.expenseId] = id
            this[FindingTable.position] = position
            this[FindingTable.code] = finding.code
            this[FindingTable.severity] = finding.severity
            this[FindingTable.details] = finding.details
        }
    }

    companion object {
        /** The expenses that this person can still change: in no claim, or in one that is a draft or was sent back. */
        internal fun withOwner(personId: Uuid): Query =
            ExpenseTable
                .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)
                .select(ExpenseTable.id)
                .where {
                    (ExpenseTable.ownerId eq personId) and
                        (
                            ExpenseTable.claimId.isNull() or
                                (ClaimTable.state inList ClaimState.entries.filter(ClaimState::isWithOwner))
                        )
                }
    }
}
