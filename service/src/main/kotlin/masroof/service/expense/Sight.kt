package masroof.service.expense

import masroof.core.claim.ClaimState
import masroof.core.expense.Role
import masroof.core.rule.Finding
import masroof.service.api.SpendingScope
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/**
 * What a person may see of expenses and claims. One definition for lists, for single things, for sums and for what a finding tells about
 * others:
 *
 * - the own ones, always;
 * - of others only what has been handed in; a draft is visible to nobody but its owner;
 * - of whom: a manager sees the people who report to them, finance and administrators see everybody.
 *
 * All conditions expect the owner joined as [PersonTable] and the claim as [ClaimTable].
 */
data class Sight(
    val personId: Uuid,
    val worldId: Uuid,
    val role: Role,
) {
    /** A visitor sees the company around the own world, but not the worlds of other visitors. */
    val worlds: List<Uuid> = listOf(COMPANY_WORLD, worldId).distinct()

    val seesEverybody: Boolean get() = role == Role.finance || role == Role.admin

    /** Handed in, and by somebody whose things are open to this person. */
    fun handedInByOthers(): Op<Boolean> =
        (ClaimTable.state neq ClaimState.draft) and (ClaimTable.worldId inList worlds) and
            (if (seesEverybody) Op.TRUE else reportsToMe())

    private fun reportsToMe(): Op<Boolean> = PersonTable.managerId eq personId

    /** What stands in a list with this scope. Whether the role may ask for it is decided before. */
    fun expensesOf(scope: SpendingScope): Op<Boolean> =
        if (scope == SpendingScope.mine) ExpenseTable.ownerId eq personId else handedInTo(scope)

    fun claimsOf(scope: SpendingScope): Op<Boolean> =
        if (scope == SpendingScope.mine) ClaimTable.ownerId eq personId else handedInTo(scope)

    private fun handedInTo(scope: SpendingScope): Op<Boolean> =
        handedInByOthers() and (if (scope == SpendingScope.team) reportsToMe() else Op.TRUE)

    fun claims(): Op<Boolean> = (ClaimTable.ownerId eq personId) or handedInByOthers()

    fun expenses(): Op<Boolean> = (ExpenseTable.ownerId eq personId) or handedInByOthers()

    /** Those of these people whose claims are open to this person. */
    fun peopleInSight(
        tx: JdbcTransaction,
        people: Collection<Uuid>,
    ): Set<Uuid> {
        val others = people.toSet() - personId
        if (others.isEmpty()) return setOf(personId)
        val seen =
            PersonTable
                .select(PersonTable.id)
                .where {
                    (PersonTable.id inList others) and (PersonTable.worldId inList worlds) and
                        (if (seesEverybody) Op.TRUE else reportsToMe())
                }.map { it[PersonTable.id] }
        return seen.toSet() + personId
    }

    /** Findings as this person may read them: of an expense that somebody else has handed in only that there is one. */
    fun mayRead(
        tx: JdbcTransaction,
        findings: List<Finding>,
    ): List<Finding> {
        val people = peopleInSight(tx, findings.flatMap { it.speaksOf })
        return findings.map { it.seenBy(people::contains) }
    }

    companion object {
        /** For somebody who acts without a request: the colleagues in the world of a visitor. */
        @Suppress("UnusedParameter")
        fun of(
            tx: JdbcTransaction,
            personId: Uuid,
        ): Sight =
            PersonTable
                .select(PersonTable.worldId, PersonTable.role)
                .where { PersonTable.id eq personId }
                .single()
                .let { Sight(personId, it[PersonTable.worldId], it[PersonTable.role]) }
    }
}

/** The owners of the other expenses that a finding mentions. */
internal val Finding.speaksOf: List<Uuid>
    get() = (listOfNotNull(details.other) + details.others.orEmpty()).mapNotNull { it.ownerId }
