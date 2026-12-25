package masroof.service.card

import kotlinx.datetime.LocalDate
import kotlinx.datetime.yearMonth
import masroof.core.LocalText
import masroof.core.calendar.Dubai
import masroof.core.money.Money
import masroof.service.api.Card
import masroof.service.api.CardList
import masroof.service.api.CardRef
import masroof.service.api.ExpenseSummary
import masroof.service.api.PersonRef
import masroof.service.api.ProblemCode
import masroof.service.api.SpendingScope
import masroof.service.api.Suggestion
import masroof.service.api.Tally
import masroof.service.api.Transaction
import masroof.service.api.TransactionAction
import masroof.service.api.TransactionDetail
import masroof.service.api.TransactionMatch
import masroof.service.api.TransactionPage
import masroof.service.api.TransactionState
import masroof.service.api.fils
import masroof.service.db.CardTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.MatchCandidateTable
import masroof.service.db.PersonTable
import masroof.service.db.containsWords
import masroof.service.db.ownFirst
import masroof.service.expense.ExpenseRows
import masroof.service.http.refuse
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Sum
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.exists
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.not
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** The filters of the list. What is null does not filter. */
data class TransactionFilter(
    val scope: SpendingScope = SpendingScope.mine,
    val cardId: Uuid? = null,
    val state: TransactionState? = null,
    val suggested: Boolean? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val words: String? = null,
)

/** Company cards and what was paid with them, as somebody may see it. Changes are made by [CardActions]. */
class Cards(
    private val clock: Clock,
) {
    fun list(
        tx: JdbcTransaction,
        viewer: Caller,
    ): CardList {
        val month = Dubai.today(clock).yearMonth
        val rows =
            CardTable
                .join(PersonTable, JoinType.INNER, CardTable.holderId, PersonTable.id)
                .select(cardColumns + CardTable.monthlyLimitFils)
                .where { viewer.maySeeOfHolder() }
                .orderBy(PersonTable.name to SortOrder.ASC, CardTable.label to SortOrder.ASC, CardTable.id to SortOrder.ASC)
                .limit(MOST_CARDS)
                .toList()
        val ids = rows.map { it[CardTable.id] }
        val spent =
            tallies(ids) {
                (CardTransactionTable.happenedOn greaterEq month.firstDay) and
                    (CardTransactionTable.happenedOn lessEq month.lastDay)
            }
        val open = tallies(ids) { CardTransactionTable.state eq TransactionState.open }
        val cards =
            rows.map {
                val id = it[CardTable.id]
                Card(
                    card = it.cardRef(),
                    monthlyLimit = it[CardTable.monthlyLimitFils].fils(),
                    spent = spent[id]?.total ?: Money.zero(),
                    open = open[id] ?: Tally.nothing,
                )
            }
        val (own, others) = cards.partition { it.card.holder.id == viewer.id }
        return CardList(own + others)
    }

    fun transactions(
        tx: JdbcTransaction,
        viewer: Caller,
        filter: TransactionFilter,
        page: Int,
        limit: Int,
    ): TransactionPage {
        val scope = viewer.holdersIn(filter.scope)
        val matching = payments.select(CardTransactionTable.id).where { scope and conditions(viewer, filter) }
        val total = matching.copy().count().toInt()
        val isToDo = filter.state == TransactionState.open || filter.suggested != null
        val toDo = listOf(ownFirst(CardTransactionTable.worldId, viewer.worldId)).filter { isToDo }
        val newestFirst = listOf(CardTransactionTable.happenedOn to SortOrder.DESC, CardTransactionTable.id to SortOrder.DESC)
        val ids =
            matching
                .orderBy(*(toDo + newestFirst).toTypedArray())
                .limit(limit)
                .offset((page - 1L) * limit)
                .map { it[CardTransactionTable.id] }
        val isOpen = scope and (CardTransactionTable.state eq TransactionState.open)
        return TransactionPage(
            items = shown(tx, viewer, ids),
            page = page,
            limit = limit,
            total = total,
            open = open(viewer, filter.scope),
            suggested =
                payments
                    .select(CardTransactionTable.id)
                    .where { isOpen and hasSuggestion(viewer) }
                    .count()
                    .toInt(),
        )
    }

    /** What has no receipt yet, the same number as above the list; for the home page. */
    fun open(
        viewer: Caller,
        scope: SpendingScope,
    ): Tally = tally(viewer.holdersIn(scope) and (CardTransactionTable.state eq TransactionState.open))

    fun transaction(
        tx: JdbcTransaction,
        viewer: Caller,
        id: Uuid,
    ): TransactionDetail {
        val transaction = shown(tx, viewer, listOf(id)).singleOrNull() ?: refuse(ProblemCode.not_found)
        val candidates = candidates(tx, viewer, listOf(id)) { Op.TRUE }[id].orEmpty()
        return TransactionDetail(transaction, candidates, actions(viewer, transaction, candidates))
    }

    /** What the buttons are for. The same conditions stand in [CardActions]; this list only spares somebody a refusal. */
    private fun actions(
        viewer: Caller,
        transaction: Transaction,
        candidates: List<Suggestion>,
    ): List<TransactionAction> =
        when {
            transaction.demoShared -> {
                emptyList()
            }

            !viewer.mayActFor(transaction.card.holder.id) -> {
                emptyList()
            }

            transaction.state == TransactionState.matched -> {
                listOf(TransactionAction.unmatch)
            }

            transaction.state == TransactionState.private -> {
                listOf(TransactionAction.not_private).filter { Repayments.progress(transaction.id) == null }
            }

            candidates.isEmpty() -> {
                listOf(TransactionAction.match, TransactionAction.private)
            }

            else -> {
                listOf(TransactionAction.match, TransactionAction.refuse, TransactionAction.private)
            }
        }

    /** These payments, as far as this person may see them, in this order. */
    private fun shown(
        tx: JdbcTransaction,
        viewer: Caller,
        ids: List<Uuid>,
    ): List<Transaction> {
        if (ids.isEmpty()) return emptyList()
        val rows =
            payments
                .select(CardTransactionTable.columns + cardColumns)
                .where { (CardTransactionTable.id inList ids) and viewer.maySeeOfHolder() }
                .associateBy { it[CardTransactionTable.id] }
        val suggestions = candidates(tx, viewer, ids) { MatchCandidateTable.rank eq SUGGESTION }
        val receipts =
            ExpenseRows
                .summaries(tx, rows.values.mapNotNull { it[CardTransactionTable.expenseId] })
                .associateBy(ExpenseSummary::id)
        return ids.mapNotNull(rows::get).map { row ->
            val receipt = row[CardTransactionTable.expenseId]?.let(receipts::getValue)
            row.transaction(viewer, receipt, suggestions[row[CardTransactionTable.id]]?.single())
        }
    }

    private fun candidates(
        tx: JdbcTransaction,
        viewer: Caller,
        payments: List<Uuid>,
        which: () -> Op<Boolean>,
    ): Map<Uuid, List<Suggestion>> {
        val rows =
            candidates
                .select(MatchCandidateTable.columns)
                .where { (MatchCandidateTable.transactionId inList payments) and which() and viewer.mayBeNamed() }
                .orderBy(MatchCandidateTable.rank)
                .toList()
        val ids = rows.map { it[MatchCandidateTable.expenseId] }.distinct()
        val expenses = ExpenseRows.summaries(tx, ids).associateBy(ExpenseSummary::id)
        return rows.groupBy({ it[MatchCandidateTable.transactionId] }) {
            Suggestion(
                expenses.getValue(it[MatchCandidateTable.expenseId]).seenBy(viewer),
                it[MatchCandidateTable.score],
                it[MatchCandidateTable.reasons],
            )
        }
    }

    private fun conditions(
        viewer: Caller,
        filter: TransactionFilter,
    ): Op<Boolean> =
        listOfNotNull(
            filter.cardId?.let { CardTransactionTable.cardId eq it },
            filter.state?.let { CardTransactionTable.state eq it },
            filter.suggested?.let { wanted ->
                val has = hasSuggestion(viewer)
                (CardTransactionTable.state eq TransactionState.open) and (if (wanted) has else not(has))
            },
            filter.from?.let { CardTransactionTable.happenedOn greaterEq it },
            filter.to?.let { CardTransactionTable.happenedOn lessEq it },
            filter.words?.let {
                containsWords(
                    it,
                    CardTransactionTable.merchant,
                    CardTransactionTable.note,
                    CardTable.last4,
                    PersonTable.name,
                    PersonTable.nameAr,
                )
            },
        ).fold(Op.TRUE as Op<Boolean>) { one, other -> one and other }

    /** Whether this person sees a suggestion at the payment of the outer query. */
    private fun hasSuggestion(viewer: Caller): Op<Boolean> =
        exists(
            MatchCandidateTable
                .join(ExpenseTable, JoinType.INNER, MatchCandidateTable.expenseId, ExpenseTable.id)
                .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)
                .select(MatchCandidateTable.expenseId)
                .where {
                    (MatchCandidateTable.transactionId eq CardTransactionTable.id) and
                        (MatchCandidateTable.rank eq SUGGESTION) and viewer.mayBeNamed()
                },
        )

    private fun tally(which: Op<Boolean>): Tally =
        payments
            .select(count, costs)
            .where { which }
            .single()
            .tally()

    private fun tallies(
        cards: List<Uuid>,
        which: () -> Op<Boolean>,
    ): Map<Uuid, Tally> =
        CardTransactionTable
            .select(CardTransactionTable.cardId, count, costs)
            .where { (CardTransactionTable.cardId inList cards) and which() }
            .groupBy(CardTransactionTable.cardId)
            .associate { it[CardTransactionTable.cardId] to it.tally() }

    private fun ResultRow.tally() = Tally(this[count].toInt(), (this[costs] ?: 0).fils())

    internal companion object {
        const val MOST_CARDS = 200

        private val count = CardTransactionTable.id.count()
        private val costs = Sum(CardTransactionTable.billedFils + CardTransactionTable.feeFils, LongColumnType())

        private val cardColumns =
            listOf(CardTable.id, CardTable.label, CardTable.last4) +
                listOf(PersonTable.id, PersonTable.name, PersonTable.nameAr, PersonTable.departmentId)

        /** A payment with its card and the person who holds it. */
        internal val payments =
            CardTransactionTable
                .join(CardTable, JoinType.INNER, CardTransactionTable.cardId, CardTable.id)
                .join(PersonTable, JoinType.INNER, CardTransactionTable.holderId, PersonTable.id)

        private val candidates =
            MatchCandidateTable
                .join(CardTransactionTable, JoinType.INNER, MatchCandidateTable.transactionId, CardTransactionTable.id)
                .join(ExpenseTable, JoinType.INNER, MatchCandidateTable.expenseId, ExpenseTable.id)
                .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)

        private fun ResultRow.cardRef() =
            CardRef(
                id = this[CardTable.id],
                label = this[CardTable.label],
                last4 = this[CardTable.last4],
                holder =
                    PersonRef(
                        id = this[PersonTable.id],
                        name = LocalText(this[PersonTable.name], this[PersonTable.nameAr]),
                        departmentId = this[PersonTable.departmentId],
                    ),
            )

        private fun ResultRow.transaction(
            viewer: Caller,
            receipt: ExpenseSummary?,
            suggestion: Suggestion?,
        ) = Transaction(
            id = this[CardTransactionTable.id],
            card = cardRef(),
            merchant = this[CardTransactionTable.merchant],
            country = this[CardTransactionTable.country],
            happenedOn = this[CardTransactionTable.happenedOn],
            postedOn = this[CardTransactionTable.postedOn],
            amount = Money(this[CardTransactionTable.amountMinor], this[CardTransactionTable.currency]),
            billed = this[CardTransactionTable.billedFils].fils(),
            fee = this[CardTransactionTable.feeFils].fils(),
            state = this[CardTransactionTable.state],
            match =
                receipt?.let {
                    TransactionMatch(
                        expense = it.seenBy(viewer),
                        how = this[CardTransactionTable.matchHow]!!,
                        score = this[CardTransactionTable.matchScore],
                        reasons = this[CardTransactionTable.matchReasons]!!,
                    )
                },
            suggestion = suggestion,
            note = this[CardTransactionTable.note],
            demoShared = this[CardTransactionTable.worldId] != viewer.worldId,
            version = this[CardTransactionTable.version],
        )
    }
}

/** The holder, and finance for everybody. A manager looks. */
internal fun Caller.mayActFor(holderId: Uuid): Boolean = id == holderId || seesEverybody
