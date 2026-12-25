package masroof.service.card

import masroof.core.LocalText
import masroof.core.money.Money
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.PersonRef
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.Repayment
import masroof.service.api.RepaymentPage
import masroof.service.api.RepaymentState
import masroof.service.api.SettleHow
import masroof.service.api.SettleRequest
import masroof.service.api.Tally
import masroof.service.api.fils
import masroof.service.db.CardTransactionTable
import masroof.service.db.PersonTable
import masroof.service.db.RepaymentOpenView
import masroof.service.db.RepaymentPartTable
import masroof.service.db.RepaymentTable
import masroof.service.db.lockPeople
import masroof.service.db.ownFirst
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.http.refuse
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Private spending on a company card, which the holder owes to the company until it is kept back, transferred or let go. */
class Repayments(
    private val clock: Clock,
) {
    /** The own ones; for finance and administrators all. `open` is what is owed in all of them, whatever the filter. */
    fun list(
        tx: JdbcTransaction,
        viewer: Caller,
        state: RepaymentState?,
        page: Int,
        limit: Int,
    ): RepaymentPage {
        val sight = viewer.maySeeRepayments()
        val matching = everything.select(columns).where { sight and has(state) }
        val total = matching.copy().count().toInt()
        val toDo = listOf(ownFirst(RepaymentTable.worldId, viewer.worldId)).filter { state == RepaymentState.open }
        val newestFirst = listOf(CardTransactionTable.happenedOn to SortOrder.DESC, RepaymentTable.id to SortOrder.DESC)
        val items =
            matching
                .orderBy(*(toDo + newestFirst).toTypedArray())
                .limit(limit)
                .offset((page - 1L) * limit)
                .map { it.repayment(viewer) }
        return RepaymentPage(items, page, limit, total, owed(sight).total)
    }

    /** What this person owes the company; for the home page. */
    fun owedBy(viewer: Caller): Tally =
        owed((RepaymentTable.worldId inList viewer.worlds) and (RepaymentTable.personId eq viewer.id))

    private fun owed(which: Op<Boolean>): Tally {
        val count = RepaymentTable.id.count()
        val sum = RepaymentOpenView.openFils.sum()
        val row = everything.select(count, sum).where { which and has(RepaymentState.open) }.single()
        return Tally(row[count].toInt(), (row[sum] ?: 0).fils())
    }

    /**
     * The person has transferred the rest, or finance lets it go. A deduction is no choice here: it happens with a payment, and while one is
     * planned the rest is not free. Nobody settles what they owe themselves.
     */
    fun settle(
        tx: JdbcTransaction,
        caller: Caller,
        id: Uuid,
        wanted: SettleRequest,
    ): Repayment {
        val debtor = row(caller, id)[RepaymentTable.personId]
        tx.lockPeople(listOf(debtor))
        val there = row(caller, id)
        caller.mustOwn(there[RepaymentTable.worldId])
        if (debtor == caller.id) refuse(ProblemCode.own_claim)
        checkVersion(wanted.version, there[RepaymentTable.version])
        val open = there[RepaymentOpenView.openFils]
        there[RepaymentTable.settled]?.let { refuse(ProblemCode.wrong_state, ProblemDetails(state = it.name)) }
        if (open == 0L) refuse(ProblemCode.wrong_state, ProblemDetails(state = RepaymentState.deducted.name))
        val note = wanted.note.trim()
        if (wanted.how == SettleHow.waived && note.isEmpty()) invalid("note", FieldProblemCode.required)
        val now = clock.now()
        RepaymentPartTable.insert {
            it[repaymentId] = id
            it[personId] = debtor
            it[amountFils] = open
            it[byId] = caller.id
            it[at] = now
        }
        RepaymentTable.update({ RepaymentTable.id eq id }) {
            it[settled] = RepaymentState.valueOf(wanted.how.name)
            it[RepaymentTable.note] = note
            it[version] = version + 1
        }
        ActivityLog.add(
            tx = tx,
            worldId = there[RepaymentTable.worldId],
            kind = ActivityKind.repayment_settled,
            at = now,
            by = caller.id,
            about = there[CardTransactionTable.merchant],
            link = Link(LinkKind.transaction, there[RepaymentTable.transactionId].toString()),
            ownerId = debtor,
            amount = open.fils(),
        )
        return row(caller, id).repayment(caller)
    }

    private fun row(
        viewer: Caller,
        id: Uuid,
    ): ResultRow =
        everything.select(columns).where { (RepaymentTable.id eq id) and viewer.maySeeRepayments() }.singleOrNull()
            ?: refuse(ProblemCode.not_found)

    private fun Caller.maySeeRepayments(): Op<Boolean> =
        (RepaymentTable.worldId inList worlds) and (if (seesEverybody) Op.TRUE else RepaymentTable.personId eq id)

    private fun has(state: RepaymentState?): Op<Boolean> =
        when (state) {
            null -> Op.TRUE
            RepaymentState.open -> RepaymentTable.settled.isNull()
            else -> RepaymentTable.settled eq state
        }

    private fun ResultRow.repayment(viewer: Caller) =
        Repayment(
            id = this[RepaymentTable.id],
            person =
                PersonRef(
                    this[PersonTable.id],
                    LocalText(this[PersonTable.name], this[PersonTable.nameAr]),
                    this[PersonTable.departmentId],
                ),
            transactionId = this[RepaymentTable.transactionId],
            merchant = this[CardTransactionTable.merchant],
            happenedOn = this[CardTransactionTable.happenedOn],
            amount = this[RepaymentTable.amountFils].fils(),
            open = this[RepaymentOpenView.openFils].fils(),
            state = this[RepaymentTable.settled] ?: RepaymentState.open,
            note = this[RepaymentTable.note],
            demoShared = this[RepaymentTable.worldId] != viewer.worldId,
            version = this[RepaymentTable.version],
        )

    internal companion object {
        private val everything =
            RepaymentTable
                .join(RepaymentOpenView, JoinType.INNER, RepaymentTable.id, RepaymentOpenView.repaymentId)
                .join(CardTransactionTable, JoinType.INNER, RepaymentTable.transactionId, CardTransactionTable.id)
                .join(PersonTable, JoinType.INNER, RepaymentTable.personId, PersonTable.id)

        private val columns =
            RepaymentTable.columns + RepaymentOpenView.openFils +
                listOf(CardTransactionTable.merchant, CardTransactionTable.happenedOn) +
                listOf(PersonTable.id, PersonTable.name, PersonTable.nameAr, PersonTable.departmentId)

        /** The payment was private: its holder owes all of it, with the fee that the bank took. */
        internal fun begin(
            payment: ResultRow,
            now: Instant,
        ) {
            RepaymentTable.insert {
                it[id] = Uuid.generateV7()
                it[worldId] = payment[CardTransactionTable.worldId]
                it[personId] = payment[CardTransactionTable.holderId]
                it[transactionId] = payment[CardTransactionTable.id]
                it[amountFils] = payment.costs().amount
                it[createdAt] = now
            }
        }

        /** How far a repayment has come; null while nothing was kept back, transferred or waived. */
        internal fun progress(transactionId: Uuid): RepaymentState? {
            val repayment =
                RepaymentTable
                    .select(RepaymentTable.id, RepaymentTable.settled)
                    .where { RepaymentTable.transactionId eq transactionId }
                    .singleOrNull() ?: return null
            val hasParts =
                RepaymentPartTable
                    .select(RepaymentPartTable.id)
                    .where {
                        (RepaymentPartTable.repaymentId eq repayment[RepaymentTable.id]) and
                            (RepaymentPartTable.live eq true)
                    }.limit(1)
                    .any()
            return repayment[RepaymentTable.settled] ?: RepaymentState.deducted.takeIf { hasParts }
        }

        /** It was no private payment after all. Only while [progress] says nothing. */
        internal fun forget(transactionId: Uuid) {
            RepaymentTable.deleteWhere { RepaymentTable.transactionId eq transactionId }
        }
    }
}
