package masroof.service.claim

import kotlinx.datetime.LocalDate
import masroof.core.calendar.Dubai
import masroof.core.claim.ApprovalStep
import masroof.core.claim.CheckedExpense
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimButton
import masroof.core.claim.ClaimFacts
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.claim.Outcome
import masroof.core.claim.Refusal
import masroof.core.rule.FindingCounts
import masroof.service.api.ApprovalResult
import masroof.service.api.ApproveTogether
import masroof.service.api.ApprovedTogether
import masroof.service.api.Claim
import masroof.service.api.ClaimActionRequest
import masroof.service.api.ClaimUpdate
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.NewClaim
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.NumberKind
import masroof.service.db.PersonTable
import masroof.service.db.lockPeople
import masroof.service.db.nextNumber
import masroof.service.expense.ExpenseRows
import masroof.service.expense.Findings
import masroof.service.expense.Sight
import masroof.service.expense.expensesOf
import masroof.service.expense.findings
import masroof.service.expense.oneLine
import masroof.service.http.ProblemException
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.http.refuse
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * What people do with claims. Everything about a claim happens under the lock of its owner ([lockPeople]): so an expense cannot change while
 * its claim is handed in, and of two decisions at the same moment the second one sees the first.
 *
 * Which step follows which, and who may take it, stands in the engine (`ClaimFlow`). Here it is asked and written down.
 */
class Claims(
    private val clock: Clock,
    private val watch: ClaimWatch,
) {
    // -------------------------------------------------------------------- with the owner

    fun create(
        tx: JdbcTransaction,
        me: Sight,
        wanted: NewClaim,
    ): Claim {
        tx.lockPeople(listOf(me.personId))
        val title = title(wanted.title)
        val now = clock.now()
        val claimId = Uuid.generateV7()
        checkExpenses(me, wanted.expenseIds, claimId)
        ClaimTable.insert {
            it[id] = claimId
            it[worldId] = me.worldId
            it[ownerId] = me.personId
            it[ClaimTable.title] = title
            it[createdAt] = now
            it[updatedAt] = now
        }
        ClaimHistory.write(tx, claimId, listOf(HistoryKind.created), me.personId, "", now)
        put(wanted.expenseIds, claimId, now)
        Findings(tx, me.personId).recheck(Dubai.today(clock))
        return ClaimRows.detail(tx, claimId, me)
    }

    /** The claim holds exactly these expenses afterwards; those that are not in the list are loose again. */
    fun update(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        wanted: ClaimUpdate,
    ): Claim {
        val row = locked(tx, me, id)
        mayDo(tx, me, row, ClaimButton.edit)
        checkVersion(wanted.version, row[ClaimTable.version])
        val title = title(wanted.title)
        checkExpenses(me, wanted.expenseIds, id)
        val now = clock.now()
        val takenOut = expensesOf(id) - wanted.expenseIds.toSet()
        put(takenOut, null, now)
        put(wanted.expenseIds, id, now)
        ClaimTable.update({ ClaimTable.id eq id }) {
            it[ClaimTable.title] = title
            it[version] = version + 1
            it[updatedAt] = now
        }
        Findings(tx, me.personId).recheck(Dubai.today(clock))
        return ClaimRows.detail(tx, id, me)
    }

    /** Only a claim that nobody else has ever seen. Its expenses stay. */
    fun delete(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        version: Int,
    ) {
        val row = locked(tx, me, id)
        mayDo(tx, me, row, ClaimButton.delete)
        checkVersion(version, row[ClaimTable.version])
        put(expensesOf(id), null, clock.now())
        ClaimTable.deleteWhere { ClaimTable.id eq id }
        Findings(tx, me.personId).recheck(Dubai.today(clock))
    }

    // -------------------------------------------------------------------- the way of a claim

    /** Which claims somebody may look at stands in [Sight]; what they do not see is not there for them. */
    fun show(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): Claim {
        val isHidden =
            ClaimRows.everything
                .select(ClaimTable.id)
                .where { (ClaimTable.id eq id) and me.claims() }
                .empty()
        if (isHidden) refuse(ProblemCode.not_found)
        return ClaimRows.detail(tx, id, me)
    }

    fun act(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        wanted: ClaimActionRequest,
    ): Claim {
        val row = locked(tx, me, id)
        val outcome = step(tx, me, row, wanted.action, wanted.reason.trim(), wanted.version, onlyClean = false)
        if (outcome is Outcome.Refused) refuse(outcome.why.problem, outcome.details)
        return ClaimRows.detail(tx, id, me)
    }

    /**
     * The same step for a colleague of a visitor, who is a part of the demo and sits in front of no screen. It goes the way that everybody
     * goes and is refused like everybody; only the version is that of this moment.
     */
    fun decide(
        tx: JdbcTransaction,
        by: Uuid,
        id: Uuid,
        action: ClaimAction,
        reason: String = "",
    ): Claim {
        val row = ClaimRows.row(id) ?: refuse(ProblemCode.not_found)
        return act(tx, Sight.of(tx, by), id, ClaimActionRequest(action, reason, row[ClaimTable.version]))
    }

    /**
     * Several clean claims at once. Each is decided by itself: one that is not possible any more does not stop the others, and the answer
     * says for each what happened. All of it is one transaction, so a request that is sent twice is still answered once.
     */
    fun approveTogether(
        tx: JdbcTransaction,
        me: Sight,
        wanted: ApproveTogether,
    ): ApprovedTogether {
        val rows = wanted.claims.map { ClaimRows.row(it.id)?.takeIf { row -> known(me, row) } }
        val unknown = rows.indices.filter { rows[it] == null }
        if (unknown.isNotEmpty()) invalid(unknown.map { FieldProblem("claims[$it].id", FieldProblemCode.does_not_exist) })
        tx.lockPeople(rows.map { it!![ClaimTable.ownerId] })
        return ApprovedTogether(
            wanted.claims.map { claim ->
                val problem =
                    try {
                        val row = ClaimRows.row(claim.id)!!
                        if (row[ClaimTable.worldId] != me.worldId) refuse(ProblemCode.demo_shared)
                        val outcome = step(tx, me, row, ClaimAction.approve, "", claim.version, onlyClean = true)
                        (outcome as? Outcome.Refused)?.why?.problem
                    } catch (refusal: ProblemException) {
                        refusal.code
                    }
                ApprovalResult(claim.id, ClaimRows.row(claim.id)!![ClaimTable.state], problem)
            },
        )
    }

    /**
     * After an action that the rules have stopped: that refusal undoes everything, the new findings as well. They are kept here once more,
     * or the person would look for a reason that nobody can see.
     */
    fun keepFindings(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ) {
        val row = locked(tx, me, id)
        lookAgain(tx, row, Dubai.today(clock))
    }

    fun comment(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        text: String,
    ): Claim {
        val row = locked(tx, me, id)
        // Whoever knew the claim before it was taken back does not see it now.
        if (row[ClaimTable.state] == ClaimState.draft && row[ClaimTable.ownerId] != me.personId) refuse(ProblemCode.not_found)
        if (text.isBlank()) invalid("text", FieldProblemCode.required)
        ClaimHistory.write(tx, id, listOf(HistoryKind.commented), me.personId, text.trim(), clock.now())
        return ClaimRows.detail(tx, id, me)
    }

    /**
     * One step of the table. What the rules say is asked again before a claim is handed in and before it is approved, and kept whatever
     * comes out: whoever is refused shall see why.
     */
    private fun step(
        tx: JdbcTransaction,
        me: Sight,
        row: ResultRow,
        action: ClaimAction,
        reason: String,
        version: Int,
        onlyClean: Boolean,
    ): Outcome {
        val id = row[ClaimTable.id]
        val flow = tx.claimFlow()
        // First whether this person may do it in this state: for that the findings do not matter.
        val early = flow.act(ClaimRows.facts(row, checked(tx, id)), action, me.actor)
        if (early is Outcome.Refused && early.why in setOf(Refusal.forbidden, Refusal.own_claim, Refusal.wrong_state)) {
            refuse(
                early.why.problem,
                ProblemDetails(state = row[ClaimTable.state].name).takeIf { early.why == Refusal.wrong_state },
            )
        }
        checkVersion(version, row[ClaimTable.version])
        if (action in needReason &&
            reason.length < SHORTEST_REASON
        ) {
            invalid("reason", FieldProblemCode.too_short, SHORTEST_REASON.toLong())
        }

        val now = clock.now()
        val today = Dubai.today(clock)
        val owner = row[ClaimTable.ownerId]
        if (action == ClaimAction.submit || action == ClaimAction.approve) lookAgain(tx, row, today)
        val facts = ClaimRows.facts(row, checked(tx, id))
        if (onlyClean && !FindingCounts.of(facts.expenses.flatMap { it.findings }).isClean) {
            return Outcome.Refused(Refusal.stopped_by_rules)
        }
        val outcome = flow.act(facts, action, me.actor)
        if (outcome is Outcome.Moved) {
            move(tx, id, row, outcome, me.personId, reason, now)
            // What is still with the owner can look different now: a draft with the same receipt is the second one from here on.
            Findings(tx, owner).recheck(today)
        }
        return outcome
    }

    /**
     * What the rules of this moment say about the claim. One that was handed in is judged as of that day: it does not grow too old on the
     * table of a manager who is on leave.
     */
    private fun lookAgain(
        tx: JdbcTransaction,
        row: ResultRow,
        today: LocalDate,
    ) {
        val asOf = row[ClaimTable.submittedAt]?.takeIf { row[ClaimTable.state].isWaiting }?.let(Dubai::dayOf) ?: today
        Findings(tx, row[ClaimTable.ownerId]).checkAndKeep(ExpenseRows.facts(tx, expensesOf(row[ClaimTable.id])), asOf)
    }

    private fun move(
        tx: JdbcTransaction,
        id: Uuid,
        row: ResultRow,
        to: Outcome.Moved,
        by: Uuid,
        reason: String,
        now: Instant,
    ) {
        ClaimHistory.write(tx, id, to.history, by, reason, now)
        val isHandedIn = HistoryKind.submitted in to.history
        // The number comes last: everybody who hands something in at this moment waits for it.
        val number = row[ClaimTable.number] ?: if (isHandedIn) tx.nextNumber(NumberKind.claim, Dubai.dayOf(now).year) else null
        ClaimTable.update({ ClaimTable.id eq id }) {
            it[state] = to.state
            it[ClaimTable.number] = number
            it[version] = version + 1
            it[updatedAt] = now
            if (to.newRound) {
                it[submittedAt] = if (isHandedIn) now else null
                it[decidedAt] = null
                it[managerBy] = null
                it[managerAt] = null
                it[financeBy] = null
                it[financeAt] = null
            }
            if (to.step == ApprovalStep.manager) {
                it[managerBy] = by
                it[managerAt] = now
            }
            if (to.step == ApprovalStep.finance) {
                it[financeBy] = by
                it[financeAt] = now
            }
            if (to.state.isApproved || to.state == ClaimState.rejected) it[decidedAt] = now
        }
        watch.moved(row[ClaimTable.worldId], id)
    }

    // -------------------------------------------------------------------- small things

    /** The claim, locked together with everything of its owner, if it can be touched by this person at all. */
    private fun locked(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): ResultRow {
        val before = ClaimRows.row(id) ?: refuse(ProblemCode.not_found)
        tx.lockPeople(listOf(before[ClaimTable.ownerId]))
        // It is read again now that nobody else can change it.
        val row = ClaimRows.row(id)?.takeIf { known(me, it) } ?: refuse(ProblemCode.not_found)
        if (row[ClaimTable.worldId] != me.worldId) refuse(ProblemCode.demo_shared)
        return row
    }

    /**
     * Whether this person knows of the claim: it is their own, or it was handed in once by somebody whose claims are open to them. If it was
     * taken back a moment ago, "somebody was faster" is the better answer than "there is nothing".
     */
    private fun known(
        me: Sight,
        row: ResultRow,
    ): Boolean =
        row[ClaimTable.ownerId] == me.personId ||
            (
                row[ClaimTable.number] != null && row[ClaimTable.worldId] in me.worlds &&
                    (me.seesEverybody || row[PersonTable.managerId] == me.personId)
            )

    private fun mayDo(
        tx: JdbcTransaction,
        me: Sight,
        row: ResultRow,
        button: ClaimButton,
    ) {
        if (row[ClaimTable.ownerId] != me.personId) refuse(ProblemCode.forbidden)
        if (button !in tx.claimFlow().buttons(ClaimRows.facts(row, emptyList()), me.actor)) {
            refuse(ProblemCode.wrong_state, ProblemDetails(state = row[ClaimTable.state].name))
        }
    }

    private fun checked(
        tx: JdbcTransaction,
        claimId: Uuid,
    ): List<CheckedExpense> {
        val expenses = ExpenseRows.facts(tx, expensesOf(claimId))
        val findings = tx.findings(expenses.map { it.id })
        return expenses.map { CheckedExpense(it.id, findings[it.id].orEmpty(), it.justification) }
    }

    private fun title(typed: String): String = typed.oneLine().ifEmpty { invalid("title", FieldProblemCode.required) }

    /** They have to be of this person, and in no other claim. */
    private fun checkExpenses(
        me: Sight,
        ids: List<Uuid>,
        claimId: Uuid,
    ) {
        if (ids.isEmpty()) return
        val claims =
            ExpenseTable
                .select(ExpenseTable.id, ExpenseTable.claimId)
                .where { (ExpenseTable.id inList ids) and (ExpenseTable.ownerId eq me.personId) }
                .associate { it[ExpenseTable.id] to it[ExpenseTable.claimId] }
        val unknown = ids.indices.filter { ids[it] !in claims }
        if (unknown.isNotEmpty()) invalid(unknown.map { FieldProblem("expenseIds[$it]", FieldProblemCode.does_not_exist) })
        val elsewhere = ids.filter { claims[it] != null && claims[it] != claimId }
        if (elsewhere.isNotEmpty()) refuse(ProblemCode.already_claimed, ProblemDetails(expenseIds = elsewhere))
    }

    private fun put(
        expenses: List<Uuid>,
        claimId: Uuid?,
        now: Instant,
    ) {
        if (expenses.isEmpty()) return
        ExpenseTable.update({ ExpenseTable.id inList expenses }) {
            it[ExpenseTable.claimId] = claimId
            it[updatedAt] = now
        }
    }

    private companion object {
        val needReason = setOf(ClaimAction.request_changes, ClaimAction.reject)
        const val SHORTEST_REASON = 3
    }
}

internal val Refusal.problem: ProblemCode get() = ProblemCode.valueOf(name)

private val Outcome.Refused.details: ProblemDetails?
    get() = if (expenseIds.isEmpty()) null else ProblemDetails(expenseIds = expenseIds, count = expenseIds.size)
