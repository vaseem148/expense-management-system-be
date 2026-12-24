package masroof.service.payment

import masroof.core.calendar.Dubai
import masroof.core.claim.ClaimFlow
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.claim.Outcome
import masroof.core.claim.PaymentStep
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.NewPayment
import masroof.service.api.Payment
import masroof.service.api.PaymentAction
import masroof.service.api.PaymentActionRequest
import masroof.service.api.PaymentState
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.RepaymentState
import masroof.service.claim.ClaimHistory
import masroof.service.claim.claimFlow
import masroof.service.claim.problem
import masroof.service.db.ClaimTable
import masroof.service.db.NumberKind
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PaymentClaimTable
import masroof.service.db.PaymentLineTable
import masroof.service.db.RepaymentPartTable
import masroof.service.db.RepaymentTable
import masroof.service.db.lockPeople
import masroof.service.db.nextNumber
import masroof.service.expense.Sight
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.http.refuse
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Money goes back to the people: approved claims are put into a batch, the batch becomes a file for the bank, and when the bank has paid,
 * finance says so. Everything happens under the locks of the people who get the money ([lockPeople]), so a claim can never be in two
 * batches: whoever presses second finds it "in payment" already.
 */
class Payments(
    private val clock: Clock,
) {
    fun create(
        tx: JdbcTransaction,
        me: Sight,
        wanted: NewPayment,
    ): Payment {
        val owners =
            ClaimTable
                .select(ClaimTable.id, ClaimTable.ownerId)
                .where {
                    (ClaimTable.id inList wanted.claimIds) and (ClaimTable.worldId inList me.worlds) and
                        (ClaimTable.state neq ClaimState.draft)
                }.associate { it[ClaimTable.id] to it[ClaimTable.ownerId] }
        val unknown = wanted.claimIds.indices.filter { wanted.claimIds[it] !in owners }
        if (unknown.isNotEmpty()) invalid(unknown.map { FieldProblem("claimIds[$it]", FieldProblemCode.does_not_exist) })
        tx.lockPeople(owners.values)

        // Read again now that nobody else can move them.
        val states = states(wanted.claimIds)
        if (states.values.any { it[ClaimTable.worldId] != me.worldId }) refuse(ProblemCode.demo_shared)
        val flow = tx.claimFlow()
        states.forEach { (claimId, row) -> allowed(flow, row, PaymentStep.put_into_batch, me, claimId) }
        val dues = Dues.of(tx, ClaimTable.id inList wanted.claimIds)
        val withoutIban = dues.filter { it.iban == null }.map { it.person.id }
        if (withoutIban.isNotEmpty()) refuse(ProblemCode.iban_missing, ProblemDetails(personIds = withoutIban))
        // Cannot be: a claim without anything to pay is closed by its approval. Without this a batch could lose a claim in silence.
        check(dues.sumOf { it.claims.size } == wanted.claimIds.size) { "a claim to pay has nothing to pay" }

        val now = clock.now()
        val batchId = Uuid.generateV7()
        val batchNumber = tx.nextNumber(NumberKind.payment, Dubai.dayOf(now).year)
        PaymentBatchTable.insert {
            it[id] = batchId
            it[worldId] = me.worldId
            it[number] = batchNumber
            it[state] = PaymentState.ready
            it[createdBy] = me.personId
            it[createdAt] = now
        }
        dues.forEach { write(batchId, it, me, now) }
        move(tx, flow, states, PaymentStep.put_into_batch, me, "", now)
        return PaymentRows
            .detail(
                tx,
                me,
                PaymentRows.row(me, batchId)!!,
            ).also { tell(tx, ActivityKind.payment_created, it, me, now) }
    }

    fun show(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): Payment = PaymentRows.detail(tx, me, PaymentRows.row(me, id) ?: refuse(ProblemCode.not_found))

    fun act(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        wanted: PaymentActionRequest,
    ): Payment {
        val before = PaymentRows.row(me, id) ?: refuse(ProblemCode.not_found)
        if (before[PaymentBatchTable.worldId] != me.worldId) refuse(ProblemCode.demo_shared)
        tx.lockPeople(PaymentRows.lines(id).map { it.person.id })
        val batch = PaymentRows.row(me, id)!!
        val state = batch[PaymentBatchTable.state]
        if (state != PaymentState.ready) refuse(ProblemCode.wrong_state, ProblemDetails(state = state.name))
        checkVersion(wanted.version, batch[PaymentBatchTable.version])
        val now = clock.now()
        when (wanted.action) {
            PaymentAction.paid -> paid(tx, me, batch, wanted, now)
            PaymentAction.cancel -> cancelled(tx, me, batch, wanted, now)
        }
        val kind = if (wanted.action == PaymentAction.paid) ActivityKind.payment_paid else ActivityKind.payment_cancelled
        return PaymentRows.detail(tx, me, PaymentRows.row(me, id)!!).also { tell(tx, kind, it, me, now) }
    }

    /** For the feed. A batch has many owners and so none: its line is for finance. */
    private fun tell(
        tx: JdbcTransaction,
        kind: ActivityKind,
        batch: Payment,
        me: Sight,
        now: Instant,
    ) = ActivityLog.add(
        tx,
        worldId = me.worldId,
        kind = kind,
        at = now,
        by = me.personId,
        about = batch.number,
        link = Link(LinkKind.payment, batch.id.toString()),
        amount = batch.total,
    )

    private fun paid(
        tx: JdbcTransaction,
        me: Sight,
        batch: ResultRow,
        wanted: PaymentActionRequest,
        now: Instant,
    ) {
        val day = wanted.paidOn ?: invalid("paidOn", FieldProblemCode.required)
        if (day > Dubai.dayOf(now)) invalid("paidOn", FieldProblemCode.in_future)
        if (day < Dubai.dayOf(batch[PaymentBatchTable.createdAt])) invalid("paidOn", FieldProblemCode.too_small)
        val id = batch[PaymentBatchTable.id]
        PaymentBatchTable.update({ PaymentBatchTable.id eq id }) {
            it[state] = PaymentState.paid
            it[paidOn] = day
            it[closedBy] = me.personId
            it[closedAt] = now
            it[version] = version + 1
        }
        move(tx, tx.claimFlow(), states(claimsOf(id)), PaymentStep.batch_paid, me, "", now)
    }

    /** The claims are approved again, and what was kept back is owed again. */
    private fun cancelled(
        tx: JdbcTransaction,
        me: Sight,
        batch: ResultRow,
        wanted: PaymentActionRequest,
        now: Instant,
    ) {
        val reason = wanted.reason.trim()
        if (reason.length < SHORTEST_REASON) invalid("reason", FieldProblemCode.too_short, SHORTEST_REASON.toLong())
        val id = batch[PaymentBatchTable.id]
        val claims = claimsOf(id)
        PaymentBatchTable.update({ PaymentBatchTable.id eq id }) {
            it[state] = PaymentState.cancelled
            it[cancelReason] = reason
            it[closedBy] = me.personId
            it[closedAt] = now
            it[version] = version + 1
        }
        PaymentClaimTable.update({ PaymentClaimTable.batchId eq id }) { it[live] = false }
        val repayments = RepaymentPartTable.select(RepaymentPartTable.repaymentId).where { RepaymentPartTable.batchId eq id }
        val owedAgain = repayments.map { it[RepaymentPartTable.repaymentId] }
        RepaymentPartTable.update({ RepaymentPartTable.batchId eq id }) { it[live] = false }
        RepaymentTable.update({ RepaymentTable.id inList owedAgain }) {
            it[settled] = null
            it[version] = version + 1
        }
        move(tx, tx.claimFlow(), states(claims), PaymentStep.batch_cancelled, me, reason, now)
    }

    private fun write(
        batchId: Uuid,
        due: Due,
        me: Sight,
        now: Instant,
    ) {
        PaymentLineTable.insert {
            it[PaymentLineTable.batchId] = batchId
            it[worldId] = me.worldId
            it[personId] = due.person.id
            it[payee] = due.person.name.en
            it[iban] = due.iban!!
            it[grossFils] = due.gross
            it[deductedFils] = due.deducted
        }
        PaymentClaimTable.batchInsert(due.claims, shouldReturnGeneratedValues = false) { approved ->
            this[PaymentClaimTable.batchId] = batchId
            this[PaymentClaimTable.personId] = due.person.id
            this[PaymentClaimTable.claimId] = approved.claim.id
            this[PaymentClaimTable.amountFils] = approved.fils
        }
        RepaymentPartTable.batchInsert(due.keptBack, shouldReturnGeneratedValues = false) { part ->
            this[RepaymentPartTable.repaymentId] = part.repaymentId
            this[RepaymentPartTable.personId] = due.person.id
            this[RepaymentPartTable.batchId] = batchId
            this[RepaymentPartTable.amountFils] = part.fils
            this[RepaymentPartTable.byId] = me.personId
            this[RepaymentPartTable.at] = now
        }
        due.keptBack.forEach { part ->
            RepaymentTable.update({ RepaymentTable.id eq part.repaymentId }) {
                if (part.settles) it[settled] = RepaymentState.deducted
                it[version] = version + 1
            }
        }
    }

    private fun states(claims: List<Uuid>): Map<Uuid, ResultRow> =
        ClaimTable
            .select(ClaimTable.id, ClaimTable.ownerId, ClaimTable.worldId, ClaimTable.state)
            .where { ClaimTable.id inList claims }
            .associateBy { it[ClaimTable.id] }

    private fun claimsOf(batchId: Uuid): List<Uuid> =
        PaymentClaimTable
            .select(PaymentClaimTable.claimId)
            .where { (PaymentClaimTable.batchId eq batchId) and (PaymentClaimTable.live eq true) }
            .map { it[PaymentClaimTable.claimId] }

    /** The step that the engine allows, or the refusal. */
    private fun allowed(
        flow: ClaimFlow,
        claim: ResultRow,
        step: PaymentStep,
        me: Sight,
        claimId: Uuid,
    ): Outcome.Moved =
        when (val outcome = flow.pay(claim[ClaimTable.state], claim[ClaimTable.ownerId], step, me.personId)) {
            is Outcome.Moved -> outcome
            is Outcome.Refused -> refuse(outcome.why.problem, ProblemDetails(state = claim[ClaimTable.state].name))
        }

    private fun move(
        tx: JdbcTransaction,
        flow: ClaimFlow,
        claims: Map<Uuid, ResultRow>,
        step: PaymentStep,
        me: Sight,
        words: String,
        now: Instant,
    ) {
        claims.forEach { (claimId, row) ->
            val to = allowed(flow, row, step, me, claimId)
            ClaimTable.update({ ClaimTable.id eq claimId }) {
                it[state] = to.state
                it[version] = version + 1
                it[updatedAt] = now
            }
            ClaimHistory.write(tx, claimId, to.history, me.personId, words, now)
        }
    }

    private companion object {
        const val SHORTEST_REASON = 3
    }
}
