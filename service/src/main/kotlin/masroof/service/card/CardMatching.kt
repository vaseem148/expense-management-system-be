package masroof.service.card

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import masroof.core.claim.ClaimState
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.PaidWith
import masroof.core.match.Match
import masroof.core.match.MatchReason
import masroof.core.match.Matching
import masroof.core.money.Money
import masroof.core.rule.CardPaymentFacts
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.MatchHow
import masroof.service.api.TransactionState
import masroof.service.api.fils
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.MatchCandidateTable
import masroof.service.db.RefusedPairTable
import masroof.service.expense.ExpenseRows
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Brings the card payments of a person together with their receipts. All open payments are assigned at once, because the best receipt for one
 * payment may be the only one for another.
 *
 * What the program puts together by itself has to be sure, and the expense has to say that the company's card paid it. The rest are
 * suggestions: an expense that says "own money" may be a mistake, but correcting it changes what somebody gets back, so a person does that.
 */
object CardMatching {
    /**
     * To be called whenever a payment came in or an expense was made, changed or deleted, in the same transaction and before the findings are
     * made new. The caller has locked the person. Asking twice changes nothing.
     */
    fun rematch(
        tx: JdbcTransaction,
        holderId: Uuid,
        now: Instant,
    ) = Round(tx, holderId, now).run()
}

private class Round(
    private val tx: JdbcTransaction,
    private val holderId: Uuid,
    private val now: Instant,
) {
    private val open =
        CardTransactionTable
            .selectAll()
            .where { (CardTransactionTable.holderId eq holderId) and (CardTransactionTable.state eq TransactionState.open) }
            .toList()

    /** Pairs that the program made and that do not fit any more as they did; a new look decides whether they stay. */
    private val shaken = mutableListOf<ResultRow>()

    fun run() {
        pairsWithChangedExpense().forEach(::lookAgain)
        val payments = (open + shaken).associateBy { it[CardTransactionTable.id] }
        val facts = payments.values.map(ResultRow::payment)
        val expenses = if (facts.isEmpty()) emptyMap() else expensesFor(facts).associateBy(ExpenseFacts::id)
        val refused = refusedPairs(payments.keys)
        val matches = Matching.assign(facts, expenses.values.toList(), refused)
        val (pinned, suggested) =
            matches.partition {
                it.sure && expenses
                    .getValue(
                        it.expenseId,
                    ).paidWith == PaidWith.company_card
            }
        // First the old pairs come apart: an expense has one payment at any moment, not only at the end.
        val stay = pinned.filter { payments.getValue(it.paymentId).getOrNull(CardTransactionTable.expenseId) == it.expenseId }
        shaken.filter { row -> stay.none { it.paymentId == row[CardTransactionTable.id] } }.forEach(::release)
        stay.forEach { refresh(it.paymentId, it) }
        (pinned - stay.toSet()).forEach { pin(payments.getValue(it.paymentId), it) }
        val free = expenses.values.filter { expense -> pinned.none { it.expenseId == expense.id } }
        val partners = suggested.associateBy(Match::paymentId)
        val stillOpen = facts.filter { payment -> pinned.none { it.paymentId == payment.id } }
        keepCandidates(stillOpen.associate { it.id to candidatesOf(it, partners[it.id], free, refused) })
    }

    private fun pairsWithChangedExpense(): List<ResultRow> =
        CardTransactionTable
            .join(ExpenseTable, JoinType.INNER, CardTransactionTable.expenseId, ExpenseTable.id)
            .select(CardTransactionTable.columns)
            .where {
                (CardTransactionTable.holderId eq holderId) and
                    (
                        (ExpenseTable.updatedAt greater CardTransactionTable.matchedAt) or
                            (ExpenseTable.paidWith neq PaidWith.company_card)
                    )
            }.toList()

    private fun lookAgain(row: ResultRow) {
        val expense = ExpenseRows.facts(tx, listOf(row[CardTransactionTable.expenseId]!!)).single()
        val fit = Matching.compare(row.payment(), expense)
        // The owner says now that it was their own money, so it is no longer this payment.
        if (fit == null || expense.paidWith != PaidWith.company_card) {
            shaken += row
            return
        }
        val same = fit.score == row[CardTransactionTable.matchScore] && fit.reasons == row[CardTransactionTable.matchReasons]
        val byPerson = row[CardTransactionTable.matchHow] == MatchHow.by_person
        if (byPerson && !same) refresh(row[CardTransactionTable.id], fit)
        if (!byPerson && !same) shaken += row
    }

    /**
     * What could belong to these payments: everything of the person without a payment that says "company card", and what says "own money"
     * as long as it can still be corrected.
     */
    private fun expensesFor(payments: List<CardPaymentFacts>): List<ExpenseFacts> {
        val from = payments.minOf(CardPaymentFacts::happenedOn) - NEAR
        val to = payments.maxOf(CardPaymentFacts::happenedOn) + NEAR
        val ids =
            ExpenseRows.everything
                .select(ExpenseTable.id)
                .where {
                    (ExpenseTable.ownerId eq holderId) and ExpenseTable.spentOn.between(from, to) and
                        (
                            CardTransactionTable.id.isNull() or
                                (CardTransactionTable.id inList shaken.map { it[CardTransactionTable.id] })
                        ) and
                        (
                            (ExpenseTable.paidWith eq PaidWith.company_card) or ExpenseTable.claimId.isNull() or
                                (ClaimTable.state inList ClaimState.entries.filter(ClaimState::isWithOwner))
                        )
                }.map { it[ExpenseTable.id] }
        return ExpenseRows.facts(tx, ids)
    }

    private fun refusedPairs(payments: Collection<Uuid>): Set<Pair<Uuid, Uuid>> =
        RefusedPairTable
            .selectAll()
            .where { RefusedPairTable.transactionId inList payments }
            .map { it[RefusedPairTable.transactionId] to it[RefusedPairTable.expenseId] }
            .toSet()

    /** The partner from the assignment stands first; it is the suggestion. A payment without one has candidates at most. */
    private fun candidatesOf(
        payment: CardPaymentFacts,
        partner: Match?,
        free: List<ExpenseFacts>,
        refused: Set<Pair<Uuid, Uuid>>,
    ): List<Candidate> {
        val others = Matching.candidates(payment, free, refused, MOST_CANDIDATES).filter { it.expenseId != partner?.expenseId }
        val first = listOfNotNull(partner?.let { Candidate(it.expenseId, SUGGESTION, it.score, it.reasons) })
        return first +
            others.take(MOST_CANDIDATES - 1).mapIndexed {
                index,
                it,
                ->
                Candidate(it.expenseId, SUGGESTION + 1 + index, it.score, it.reasons)
            }
    }

    private fun pin(
        payment: ResultRow,
        match: Match,
    ) {
        CardTransactionTable.update({ CardTransactionTable.id eq match.paymentId }) {
            it[state] = TransactionState.matched
            it[expenseId] = match.expenseId
            it[matchHow] = MatchHow.by_itself
            it[matchScore] = match.score
            it[matchReasons] = match.reasons
            it[matchedBy] = null
            it[matchedAt] = now
            it[version] = version + 1
        }
        tell(payment, ActivityKind.card_matched)
    }

    private fun release(payment: ResultRow) {
        CardTransactionTable.reopen(payment[CardTransactionTable.id])
        tell(payment, ActivityKind.card_unmatched)
    }

    /** The same pair as before; only what is said about it has changed. */
    private fun refresh(
        paymentId: Uuid,
        match: Match,
    ) {
        CardTransactionTable.update({ CardTransactionTable.id eq paymentId }) {
            it[matchScore] = match.score
            it[matchReasons] = match.reasons
        }
    }

    private fun tell(
        payment: ResultRow,
        kind: ActivityKind,
    ) = payment.tell(tx, kind, now, by = null)

    /** Writes only what is different, for all payments of this person: those that are not open any more have no candidates. */
    private fun keepCandidates(wanted: Map<Uuid, List<Candidate>>) {
        val before =
            MatchCandidateTable
                .join(CardTransactionTable, JoinType.INNER, MatchCandidateTable.transactionId, CardTransactionTable.id)
                .select(MatchCandidateTable.columns)
                .where { CardTransactionTable.holderId eq holderId }
                .orderBy(MatchCandidateTable.rank)
                .groupBy({ it[MatchCandidateTable.transactionId] }) {
                    Candidate(
                        it[MatchCandidateTable.expenseId],
                        it[MatchCandidateTable.rank],
                        it[MatchCandidateTable.score],
                        it[MatchCandidateTable.reasons],
                    )
                }
        val changed = (before.keys + wanted.keys).filter { before[it].orEmpty() != wanted[it].orEmpty() }
        if (changed.isEmpty()) return
        MatchCandidateTable.deleteWhere { transactionId inList changed }
        val rows = changed.flatMap { id -> wanted[id].orEmpty().map { id to it } }
        MatchCandidateTable.batchInsert(rows, shouldReturnGeneratedValues = false) { (id, candidate) ->
            this[MatchCandidateTable.transactionId] = id
            this[MatchCandidateTable.expenseId] = candidate.expenseId
            this[MatchCandidateTable.rank] = candidate.rank
            this[MatchCandidateTable.score] = candidate.score
            this[MatchCandidateTable.reasons] = candidate.reasons
        }
    }

    private data class Candidate(
        val expenseId: Uuid,
        val rank: Int,
        val score: Int,
        val reasons: List<MatchReason>,
    )

    private companion object {
        /** Further apart nothing belongs together, whatever else fits. */
        val NEAR = DatePeriod(days = 60)
        const val MOST_CANDIDATES = 5
    }
}

/** The rank of the one that the assignment has chosen. */
internal const val SUGGESTION = 1

/** A card payment as the engine sees it. */
internal fun ResultRow.payment(): CardPaymentFacts =
    CardPaymentFacts(
        id = this[CardTransactionTable.id],
        holderId = this[CardTransactionTable.holderId],
        merchant = this[CardTransactionTable.merchant],
        happenedOn = this[CardTransactionTable.happenedOn],
        amount = Money(this[CardTransactionTable.amountMinor], this[CardTransactionTable.currency]),
        billed = this[CardTransactionTable.billedFils].fils(),
        expenseId = this[CardTransactionTable.expenseId],
        isPrivate = this[CardTransactionTable.state] == TransactionState.private,
    )

/** What the company pays for it: the amount in dirhams and the bank's fee. */
internal fun ResultRow.costs(): Money = (this[CardTransactionTable.billedFils] + this[CardTransactionTable.feeFils]).fils()

/** The payment has no receipt again. */
internal fun CardTransactionTable.reopen(id: Uuid) {
    update({ CardTransactionTable.id eq id }) {
        it[state] = TransactionState.open
        it[expenseId] = null
        it[matchHow] = null
        it[matchScore] = null
        it[matchReasons] = null
        it[matchedBy] = null
        it[matchedAt] = null
        it[version] = version + 1
    }
}

/** A line about this payment in the list of what happened. */
internal fun ResultRow.tell(
    tx: JdbcTransaction,
    kind: ActivityKind,
    at: Instant,
    by: Uuid?,
) = ActivityLog.add(
    tx = tx,
    worldId = this[CardTransactionTable.worldId],
    kind = kind,
    at = at,
    by = by,
    about = this[CardTransactionTable.merchant],
    link = Link(LinkKind.transaction, this[CardTransactionTable.id].toString()),
    ownerId = this[CardTransactionTable.holderId],
    amount = costs(),
)
