package masroof.service.card

import masroof.core.calendar.Dubai
import masroof.core.expense.PaidWith
import masroof.core.match.Matching
import masroof.service.api.ActivityKind
import masroof.service.api.FieldProblemCode
import masroof.service.api.MatchHow
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.TransactionAction
import masroof.service.api.TransactionActionRequest
import masroof.service.api.TransactionDetail
import masroof.service.api.TransactionState
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.RefusedPairTable
import masroof.service.db.lockPeople
import masroof.service.expense.ExpenseRows
import masroof.service.expense.Findings
import masroof.service.expense.changed
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.http.refuse
import masroof.service.session.Caller
import masroof.service.vat.judgeVat
import masroof.service.vat.keep
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * What people do with a card payment: say which receipt belongs to it, take a pair apart, say "not this one", or that it was private. Each
 * action happens alone with everything else of the holder, so one receipt can never end at two payments, and ends with a new look at all open
 * payments and at the findings.
 */
class CardActions(
    private val clock: Clock,
    private val cards: Cards,
) {
    fun act(
        tx: JdbcTransaction,
        caller: Caller,
        id: Uuid,
        wanted: TransactionActionRequest,
    ): TransactionDetail {
        val seen = payment(caller, id)
        val holder = seen[CardTransactionTable.holderId]
        caller.mustOwn(seen[CardTransactionTable.worldId])
        if (!caller.mayActFor(holder)) refuse(ProblemCode.forbidden)
        tx.lockPeople(listOf(holder))
        val payment = payment(caller, id)
        checkVersion(wanted.version, payment[CardTransactionTable.version])
        val state = payment[CardTransactionTable.state]
        if (wanted.action == TransactionAction.match && state == TransactionState.matched) refuse(ProblemCode.already_matched)
        if (state != before.getValue(wanted.action)) refuse(ProblemCode.wrong_state, ProblemDetails(state = state.name))
        val expenseId = expenseOf(wanted)
        val now = clock.now()
        when (wanted.action) {
            TransactionAction.match -> match(tx, caller, payment, expenseId!!, now)
            TransactionAction.unmatch -> unmatch(tx, caller, payment, now)
            TransactionAction.refuse -> refusePair(caller, payment, expenseId!!, now)
            TransactionAction.private -> private(tx, caller, payment, now)
            TransactionAction.not_private -> notPrivate(payment)
        }
        note(id, wanted, now)
        CardMatching.rematch(tx, holder, now)
        Findings(tx, holder).recheck(Dubai.today(clock))
        return cards.transaction(tx, caller, id)
    }

    /** `match` and `refuse` speak of an expense, the others do not. */
    private fun expenseOf(wanted: TransactionActionRequest): Uuid? {
        val needed = wanted.action == TransactionAction.match || wanted.action == TransactionAction.refuse
        if (needed && wanted.expenseId == null) invalid(EXPENSE, FieldProblemCode.required)
        if (!needed && wanted.expenseId != null) invalid(EXPENSE, FieldProblemCode.not_allowed)
        return wanted.expenseId
    }

    private fun match(
        tx: JdbcTransaction,
        caller: Caller,
        payment: ResultRow,
        expenseId: Uuid,
        now: Instant,
    ) {
        val expense = expense(caller, payment, expenseId)
        val isTaken =
            CardTransactionTable
                .select(
                    CardTransactionTable.id,
                ).where { CardTransactionTable.expenseId eq expenseId }
                .any()
        if (isTaken) refuse(ProblemCode.already_matched)
        if (expense[ExpenseTable.paidWith] == PaidWith.own_money) becomeCompanyCard(tx, expense, now)
        val fit = Matching.compare(payment.payment(), ExpenseRows.facts(tx, listOf(expenseId)).single())!!
        CardTransactionTable.update({ CardTransactionTable.id eq payment[CardTransactionTable.id] }) {
            it[state] = TransactionState.matched
            it[CardTransactionTable.expenseId] = expenseId
            it[matchHow] = MatchHow.by_person
            it[matchScore] = fit.score
            it[matchReasons] = fit.reasons
            it[matchedBy] = caller.id
            it[matchedAt] = now
        }
        // Whoever puts together what was refused before has changed their mind.
        RefusedPairTable.deleteWhere {
            (transactionId eq payment[CardTransactionTable.id]) and
                (RefusedPairTable.expenseId eq expenseId)
        }
        payment.tell(tx, ActivityKind.card_matched, now, caller.id)
    }

    /** The company has paid it, so nobody gets it back, and its VAT was not paid in cash. */
    private fun becomeCompanyCard(
        tx: JdbcTransaction,
        expense: ResultRow,
        now: Instant,
    ) {
        // What an approver looks at must not change under their eyes.
        val state = expense.getOrNull(ClaimTable.state)
        if (state != null && !state.isWithOwner) refuse(ProblemCode.wrong_state, ProblemDetails(state = state.name))
        val id = expense[ExpenseTable.id]
        ExpenseTable.update({ ExpenseTable.id eq id }) {
            it[paidWith] = PaidWith.company_card
            it[paidInCash] = false
            it[version] = version + 1
            it[updatedAt] = now
        }
        tx.judgeVat(id, expense[ExpenseTable.vatDecision]).keep(id)
        expense[ExpenseTable.claimId]?.let { changed(it, now) }
    }

    private fun unmatch(
        tx: JdbcTransaction,
        caller: Caller,
        payment: ResultRow,
        now: Instant,
    ) {
        remember(caller, payment, payment[CardTransactionTable.expenseId]!!, now)
        CardTransactionTable.reopen(payment[CardTransactionTable.id])
        payment.tell(tx, ActivityKind.card_unmatched, now, caller.id)
    }

    private fun refusePair(
        caller: Caller,
        payment: ResultRow,
        expenseId: Uuid,
        now: Instant,
    ) {
        expense(caller, payment, expenseId)
        remember(caller, payment, expenseId, now)
    }

    /** This pair never comes back by itself. */
    private fun remember(
        caller: Caller,
        payment: ResultRow,
        expenseId: Uuid,
        now: Instant,
    ) {
        RefusedPairTable.insertIgnore {
            it[transactionId] = payment[CardTransactionTable.id]
            it[RefusedPairTable.expenseId] = expenseId
            it[byId] = caller.id
            it[at] = now
        }
    }

    private fun private(
        tx: JdbcTransaction,
        caller: Caller,
        payment: ResultRow,
        now: Instant,
    ) {
        CardTransactionTable.update({ CardTransactionTable.id eq payment[CardTransactionTable.id] }) {
            it[state] =
                TransactionState.private
        }
        Repayments.begin(payment, now)
        payment.tell(tx, ActivityKind.card_private, now, caller.id)
    }

    private fun notPrivate(payment: ResultRow) {
        val id = payment[CardTransactionTable.id]
        Repayments.progress(id)?.let { refuse(ProblemCode.wrong_state, ProblemDetails(state = it.name)) }
        Repayments.forget(id)
        CardTransactionTable.update({ CardTransactionTable.id eq id }) { it[state] = TransactionState.open }
    }

    /** The note explains the last action. Taking a pair apart has raised the version already, so it is set here for all actions alike. */
    private fun note(
        id: Uuid,
        wanted: TransactionActionRequest,
        now: Instant,
    ) {
        CardTransactionTable.update({ CardTransactionTable.id eq id }) {
            it[note] = wanted.note.trim()
            it[version] = wanted.version + 1
        }
    }

    private fun payment(
        caller: Caller,
        id: Uuid,
    ): ResultRow =
        Cards.payments
            .select(CardTransactionTable.columns)
            .where { (CardTransactionTable.id eq id) and caller.maySeeOfHolder() }
            .singleOrNull() ?: refuse(ProblemCode.not_found)

    /** An expense of the holder that this caller may know of; any other one does not exist for them. */
    private fun expense(
        caller: Caller,
        payment: ResultRow,
        expenseId: Uuid,
    ): ResultRow {
        val row =
            ExpenseRows.everything
                .select(ExpenseTable.columns + ClaimTable.state)
                .where { (ExpenseTable.id eq expenseId) and (ExpenseTable.ownerId eq payment[CardTransactionTable.holderId]) }
                .singleOrNull()
        if (row == null || !caller.mayName(row)) invalid(EXPENSE, FieldProblemCode.does_not_exist)
        return row
    }

    private companion object {
        const val EXPENSE = "expenseId"

        /** In which state a payment has to be for an action. */
        val before =
            mapOf(
                TransactionAction.match to TransactionState.open,
                TransactionAction.refuse to TransactionState.open,
                TransactionAction.private to TransactionState.open,
                TransactionAction.unmatch to TransactionState.matched,
                TransactionAction.not_private to TransactionState.private,
            )
    }
}
