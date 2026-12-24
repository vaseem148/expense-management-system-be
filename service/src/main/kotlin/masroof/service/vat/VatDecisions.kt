package masroof.service.vat

import masroof.core.claim.ClaimState
import masroof.core.vat.VatDecision
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.Expense
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.VatDecisionRequest
import masroof.service.api.VatDecisionWanted
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.lockPeople
import masroof.service.expense.ExpenseRows
import masroof.service.expense.Sight
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.http.refuse
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * Finance decides where the receipt alone cannot: the fuel of a project day, or a judgement of our own that is wrong this once. What the law says and
 * what is missing on the receipt stay as they are, whoever signs.
 */
class VatDecisions(
    private val clock: Clock,
) {
    fun decide(
        tx: JdbcTransaction,
        caller: Caller,
        expenseId: Uuid,
        wanted: VatDecisionRequest,
    ): Expense {
        val sight = Sight(caller.id, caller.worldId, caller.role)
        val seen = row(sight, expenseId)
        caller.mustOwn(seen[ExpenseTable.worldId])
        tx.lockPeople(listOf(seen[ExpenseTable.ownerId]))
        val expense = row(sight, expenseId)
        checkVersion(wanted.version, expense[ExpenseTable.version])
        val state = expense.getOrNull(ClaimTable.state) ?: ClaimState.draft
        if (state.isWithOwner || state == ClaimState.rejected) refuse(ProblemCode.wrong_state, ProblemDetails(state = state.name))
        val decision =
            when (wanted.decision) {
                VatDecisionWanted.reclaim -> VatDecision.reclaim
                VatDecisionWanted.refuse -> VatDecision.refuse
                VatDecisionWanted.none -> null
            }
        val byItself = tx.judgeVat(expenseId, decision = null)
        val note = wanted.note.trim()
        if (decision != null) {
            if (!byItself.mayBeDecided) refuse(ProblemCode.wrong_state, ProblemDetails(state = byItself.status.name))
            if (note.isEmpty()) invalid("note", FieldProblemCode.required)
        }
        val now = clock.now()
        ExpenseTable.update({ ExpenseTable.id eq expenseId }) {
            it[vatDecision] = decision
            it[vatNote] = note.takeIf { decision != null }
            it[vatBy] = caller.id.takeIf { decision != null }
            it[vatAt] = now.takeIf { decision != null }
            it[updatedAt] = now
            it[version] = version + 1
        }
        val judged = if (decision == null) byItself else tx.judgeVat(expenseId, decision)
        judged.keep(expenseId)
        ActivityLog.add(
            tx = tx,
            worldId = expense[ExpenseTable.worldId],
            kind = ActivityKind.vat_decided,
            at = now,
            by = caller.id,
            about = expense[ExpenseTable.merchant],
            link = Link(LinkKind.expense, expenseId.toString()),
            ownerId = expense[ExpenseTable.ownerId],
            amount = judged.onReceipt,
        )
        return ExpenseRows.details(tx, listOf(expenseId), sight).single()
    }

    private fun row(
        sight: Sight,
        id: Uuid,
    ): ResultRow =
        ExpenseRows.everything
            .select(ExpenseTable.columns + ClaimTable.state)
            .where { (ExpenseTable.id eq id) and sight.expenses() }
            .singleOrNull() ?: refuse(ProblemCode.not_found)
}
