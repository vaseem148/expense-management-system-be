package masroof.service.demo

import masroof.core.calendar.Dubai
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimButton
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.demo.Replies
import masroof.core.expense.Role
import masroof.core.rule.Severity
import masroof.service.api.Claim
import masroof.service.api.NewPayment
import masroof.service.api.PaymentAction
import masroof.service.api.PaymentActionRequest
import masroof.service.api.PaymentState
import masroof.service.api.ProblemCode
import masroof.service.claim.ClaimRows
import masroof.service.claim.Claims
import masroof.service.claim.actor
import masroof.service.claim.claimFlow
import masroof.service.db.ClaimTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PersonTable
import masroof.service.db.SessionTable
import masroof.service.db.lockPeople
import masroof.service.expense.Sight
import masroof.service.expense.categories
import masroof.service.http.ProblemException
import masroof.service.payment.Payments
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * The colleagues of a visitor take their steps by themselves, as if they sat at their desks: the manager looks at a claim half a minute after it was
 * handed in, finance half a minute later, and after some minutes the money is on its way.
 *
 * They go through the same doors as everybody and are refused like everybody. What the visitor may decide is never taken away: there they wait.
 */
class Colleagues(
    private val claims: Claims,
    private val payments: Payments,
    private val bell: Bell,
    private val clock: Clock,
) {
    /**
     * Does what is due with this claim now. It was written down a while ago: the claim can have moved on or be gone in the meantime.
     *
     * @return false when it is not the turn of a colleague.
     */
    fun lookAt(
        tx: JdbcTransaction,
        claimId: Uuid,
    ): Boolean {
        val desk = Desks.of(tx, ClaimRows.row(claimId)?.get(ClaimTable.worldId) ?: return false)
        val claim = ClaimRows.row(claimId) ?: return false
        when (claim[ClaimTable.state]) {
            ClaimState.submitted, ClaimState.finance_review -> decide(tx, desk.whoDecides(tx, claim) ?: return false, claim)
            ClaimState.changes_requested -> answer(tx, desk.colleague(claim[ClaimTable.ownerId]) ?: return false, claim)
            ClaimState.approved -> bell.payLater(claim[ClaimTable.worldId])
            else -> return false
        }
        return true
    }

    /** One with a warning comes back once with a short question and goes through the second time. */
    private fun decide(
        tx: JdbcTransaction,
        by: Sight,
        row: ResultRow,
    ) {
        val id = row[ClaimTable.id]
        val claim = claims.show(tx, by, id)
        val isNew = row[ClaimTable.managerBy] == null && claim.history.none { it.kind == HistoryKind.changes_requested }
        val question = if (isNew) question(tx, claim) else null
        try {
            if (question == null) {
                claims.decide(tx, by.personId, id, ClaimAction.approve)
            } else {
                claims.decide(tx, by.personId, id, ClaimAction.request_changes, question)
            }
        } catch (refusal: ProblemException) {
            // Something has turned up since it was handed in, the same receipt in another claim for example.
            if (refusal.code != ProblemCode.stopped_by_rules) throw refusal
            claims.decide(tx, by.personId, id, ClaimAction.request_changes, Replies.STOPPED)
        }
    }

    private fun question(
        tx: JdbcTransaction,
        claim: Claim,
    ): String? {
        for (expense in claim.expenses) {
            val doubt = expense.findings.firstOrNull { it.severity == Severity.warn } ?: continue
            return Replies.question(doubt.code, tx.categories()[expense.categoryId]?.code)
        }
        return null
    }

    /** The visitor has asked a colleague something. */
    private fun answer(
        tx: JdbcTransaction,
        owner: Sight,
        row: ResultRow,
    ) {
        claims.comment(tx, owner, row[ClaimTable.id], Replies.ANSWER)
        try {
            claims.decide(tx, owner.personId, row[ClaimTable.id], ClaimAction.submit)
        } catch (refusal: ProblemException) {
            // The rules have changed and stop it now: then it stays with its owner, and the answer stands there.
            if (refusal.code !in setOf(ProblemCode.stopped_by_rules, ProblemCode.justification_needed)) throw refusal
        }
    }

    /** Everything that is approved goes into the next payment, as far as it is not the visitor who makes it. */
    fun pay(
        tx: JdbcTransaction,
        worldId: Uuid,
    ) {
        val desk = Desks.of(tx, worldId)
        val isReady =
            (ClaimTable.worldId eq worldId) and (ClaimTable.state eq ClaimState.approved) and PersonTable.iban.isNotNull()
        ClaimTable
            .join(PersonTable, JoinType.INNER, ClaimTable.ownerId, PersonTable.id)
            .select(ClaimTable.id, ClaimTable.ownerId)
            .where(isReady)
            .groupBy({ desk.whoPays(it[ClaimTable.ownerId]) }, { it[ClaimTable.id] })
            .forEach { (by, some) -> if (by != null) bell.paidLater(payments.create(tx, by, NewPayment(some)).id) }
    }

    /** The bank has done it. */
    fun paid(
        tx: JdbcTransaction,
        paymentId: Uuid,
    ) {
        val batch = PaymentBatchTable.selectAll().where { PaymentBatchTable.id eq paymentId }.singleOrNull() ?: return
        if (batch[PaymentBatchTable.state] != PaymentState.ready) return
        val by = Sight.of(tx, batch[PaymentBatchTable.createdBy])
        payments.act(
            tx,
            by,
            paymentId,
            PaymentActionRequest(PaymentAction.paid, Dubai.today(clock), "", batch[PaymentBatchTable.version]),
        )
    }
}

/**
 * Who sits where in the world of a visitor. All of them are locked: while a colleague decides, nobody changes something behind the back.
 *
 * [visitors]: those who came in through the door. For them nobody acts.
 */
internal class Desks private constructor(
    val people: List<Sight>,
    private val visitors: Set<Uuid>,
) {
    val visitor: Sight? get() = people.firstOrNull { isVisitor(it.personId) }

    fun isVisitor(personId: Uuid): Boolean = personId in visitors

    /** This person, if it is not a visitor. */
    fun colleague(personId: Uuid): Sight? = people.firstOrNull { it.personId == personId && !isVisitor(personId) }

    /** The colleague whose turn it is; null when it is nobody's, or when the visitor could do it. */
    fun whoDecides(
        tx: JdbcTransaction,
        claim: ResultRow,
    ): Sight? {
        val flow = tx.claimFlow()
        val facts = ClaimRows.facts(claim, emptyList())
        return oneOf(people.filter { ClaimButton.approve in flow.buttons(facts, it.actor) })
    }

    /** Nobody pays the own claim: that of the only accountant is paid by the administrator. */
    fun whoPays(ownerId: Uuid): Sight? {
        val others = people.filter { it.personId != ownerId }
        return oneOf(others.filter { it.role == Role.finance }.ifEmpty { others.filter { it.role == Role.admin } })
    }

    private fun oneOf(can: List<Sight>): Sight? = can.firstOrNull().takeIf { can.none { isVisitor(it.personId) } }

    companion object {
        fun of(
            tx: JdbcTransaction,
            worldId: Uuid,
        ): Desks {
            val sitsHere = (PersonTable.worldId eq worldId) and (PersonTable.active eq true)
            tx.lockPeople(PersonTable.select(PersonTable.id).where(sitsHere).map { it[PersonTable.id] })
            return Desks(
                people =
                    PersonTable
                        .select(PersonTable.id, PersonTable.role)
                        .where(sitsHere)
                        .orderBy(PersonTable.id)
                        .map { Sight(it[PersonTable.id], worldId, it[PersonTable.role]) },
                visitors =
                    SessionTable
                        .join(PersonTable, JoinType.INNER, SessionTable.personId, PersonTable.id)
                        .select(SessionTable.personId)
                        .where(PersonTable.worldId eq worldId)
                        .map { it[SessionTable.personId] }
                        .toSet(),
            )
        }
    }
}
