package masroof.service.expense

import masroof.core.calendar.Dubai
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.MerchantName
import masroof.core.expense.ReceiptFacts
import masroof.core.money.Rate
import masroof.core.money.Rates
import masroof.core.rule.Finding
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.Expense
import masroof.service.api.ExpenseCheck
import masroof.service.api.ExpenseFields
import masroof.service.api.ExpenseUpdate
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.NewExpense
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.TransactionState
import masroof.service.api.VatView
import masroof.service.card.CardMatching
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.db.lockPeople
import masroof.service.http.invalid
import masroof.service.http.refuse
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** An expense that was asked for, and whether it is new. */
data class Saved(
    val expense: Expense,
    val isNew: Boolean,
)

/**
 * What people do with their own expenses. Every change happens alone with everything else of this person ([lockPeople]) and ends with a new
 * look at all that is still in their hands: first the matching with the card payments, after it the findings.
 */
class Expenses(
    private val clock: Clock,
    private val rates: Rates,
) {
    /**
     * Saves an expense that the device has given its id. The same id again (the answer was lost, or it was sent twice when the network came
     * back) changes nothing and shows what is there.
     */
    fun create(
        tx: JdbcTransaction,
        me: Sight,
        wanted: NewExpense,
    ): Saved {
        tx.lockPeople(listOf(me.personId))
        val owner = ExpenseTable.select(ExpenseTable.ownerId).where { ExpenseTable.id eq wanted.id }.singleOrNull()
        if (owner != null) {
            if (owner[ExpenseTable.ownerId] != me.personId) invalid("id", FieldProblemCode.not_allowed)
            return Saved(show(tx, me, wanted.id), isNew = false)
        }
        if (inTheirHands(me.personId) >= MOST_AT_ONCE) invalid("id", FieldProblemCode.too_many, MOST_AT_ONCE)
        val now = clock.now()
        val receipt = receipt(tx, me, wanted, wanted.id, saving = true)
        // The clock of a phone may be wrong. An expense from tomorrow would be refused for ever, so "now" is the latest.
        val weighed = weigh(tx, me, wanted.id, wanted, minOf(wanted.capturedAt, now), receipt, Before.nothing)
        val departmentOfOwner =
            PersonTable
                .select(
                    PersonTable.departmentId,
                ).where { PersonTable.id eq me.personId }
                .single()[PersonTable.departmentId]
        val inserted =
            ExpenseTable.insertIgnore {
                it[id] = wanted.id
                it[worldId] = me.worldId
                it[ownerId] = me.personId
                it[departmentId] = departmentOfOwner
                it[capturedAt] = weighed.facts.capturedAt
                it[createdAt] = now
                it.write(weighed, now)
            }
        // Somebody else has taken this id a moment ago. With random ids that is no accident.
        if (inserted.insertedCount == 0) invalid("id", FieldProblemCode.not_allowed)
        attach(wanted.receiptId, wanted.id)
        lookAgain(tx, me.personId)
        ActivityLog.add(
            tx,
            worldId = me.worldId,
            kind = ActivityKind.expense_created,
            at = now,
            by = me.personId,
            about = weighed.facts.merchant,
            link = Link(LinkKind.expense, wanted.id.toString()),
            ownerId = me.personId,
            amount = weighed.facts.amountAed,
        )
        return Saved(show(tx, me, wanted.id), isNew = true)
    }

    fun update(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        wanted: ExpenseUpdate,
    ): Expense {
        tx.lockPeople(listOf(me.personId))
        val there = changeable(me, id, wanted.version)
        val now = clock.now()
        val receipt = receipt(tx, me, wanted, id, saving = true)
        val weighed = weigh(tx, me, id, wanted, there[ExpenseTable.capturedAt], receipt, before(tx, there))
        ExpenseTable.update({ ExpenseTable.id eq id }) {
            it.write(weighed, now)
            it[version] = version + 1
            // Finance has decided about another receipt than the one that stands here now.
            if (weighed.decision == null) {
                it[vatDecision] = null
                it[vatNote] = null
                it[vatBy] = null
                it[vatAt] = null
            }
        }
        attach(wanted.receiptId, id)
        there[ExpenseTable.claimId]?.let { changed(it, now) }
        lookAgain(tx, me.personId)
        return show(tx, me, id)
    }

    /** The receipt goes with it, and a card payment that was matched is open again. Gives the files that nobody needs any more. */
    fun delete(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        version: Int,
    ): List<String> {
        tx.lockPeople(listOf(me.personId))
        val there = changeable(me, id, version)
        CardTransactionTable.update({ CardTransactionTable.expenseId eq id }) {
            it[state] = TransactionState.open
            it[expenseId] = null
            it[matchHow] = null
            it[matchScore] = null
            it[matchReasons] = null
            it[matchedBy] = null
            it[matchedAt] = null
            it[CardTransactionTable.version] = CardTransactionTable.version + 1
        }
        val files =
            ReceiptTable
                .select(ReceiptTable.fileKey)
                .where { ReceiptTable.expenseId eq id }
                .mapNotNull { it[ReceiptTable.fileKey] }
        ReceiptTable.deleteWhere { ReceiptTable.expenseId eq id }
        ExpenseTable.deleteWhere { ExpenseTable.id eq id }
        there[ExpenseTable.claimId]?.let { changed(it, clock.now()) }
        lookAgain(tx, me.personId)
        return files
    }

    /**
     * What the rules and the VAT say about an expense while somebody still types. It is judged in its place: one that lies in a claim already
     * is looked at together with the others there. Stores nothing.
     */
    fun check(
        tx: JdbcTransaction,
        me: Sight,
        wanted: NewExpense,
    ): ExpenseCheck {
        val saved = row(wanted.id)?.takeIf { it[ExpenseTable.ownerId] == me.personId }
        val before = saved?.let { before(tx, it) } ?: Before.nothing
        val capturedAt = before.facts?.capturedAt ?: minOf(wanted.capturedAt, clock.now())
        val receipt = receipt(tx, me, wanted, wanted.id, saving = false)
        val weighed = weigh(tx, me, wanted.id, wanted, capturedAt, receipt, before)
        val others = saved?.get(ExpenseTable.claimId)?.let { claimId -> expensesOf(claimId) - wanted.id }.orEmpty()
        val findings =
            Findings(tx, me.personId)
                .check(ExpenseRows.facts(tx, others) + weighed.facts, Dubai.today(clock))
                .getValue(wanted.id)
        return ExpenseCheck(
            amountAed = weighed.facts.amountAed,
            rateMicro = weighed.rate.micro,
            rateDay = weighed.rate.day,
            findings = me.mayRead(tx, findings),
            vat = VatView(weighed.vat.status, weighed.vat.onReceipt, weighed.vat.reclaimed, weighed.vat.reasons, decision = null),
            category = null,
        )
    }

    /** Which expenses somebody may look at stands in [Sight]; what they do not see is not there for them. */
    fun show(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): Expense {
        val isHidden =
            ExpenseRows.everything
                .select(ExpenseTable.id)
                .where { (ExpenseTable.id eq id) and me.expenses() }
                .empty()
        if (isHidden) refuse(ProblemCode.not_found)
        return ExpenseRows.details(tx, listOf(id), me).single()
    }

    /** New matches with the card payments, then new findings: whether a payment has its receipt is something that the rules look at. */
    private fun lookAgain(
        tx: JdbcTransaction,
        personId: Uuid,
    ) {
        CardMatching.rematch(tx, personId, clock.now())
        Findings(tx, personId).recheck(Dubai.today(clock))
    }

    /** The expense, if this person may change it now; else the reason why not. */
    private fun changeable(
        me: Sight,
        id: Uuid,
        version: Int,
    ): ResultRow {
        val row =
            ExpenseRows.everything.select(ExpenseTable.columns + ClaimTable.state).where {
                (ExpenseTable.id eq id) and
                    me.expenses()
            }
        val there = row.singleOrNull() ?: refuse(ProblemCode.not_found)
        if (there[ExpenseTable.worldId] != me.worldId) refuse(ProblemCode.demo_shared)
        if (there[ExpenseTable.ownerId] != me.personId) refuse(ProblemCode.forbidden)
        val state = there.getOrNull(ClaimTable.state)
        if (state != null && !state.isWithOwner) refuse(ProblemCode.wrong_state, ProblemDetails(state = state.name))
        if (there[ExpenseTable.version] !=
            version
        ) {
            refuse(ProblemCode.stale, ProblemDetails(version = there[ExpenseTable.version]))
        }
        return there
    }

    private fun row(id: Uuid): ResultRow? =
        ExpenseTable.select(ExpenseTable.columns).where { ExpenseTable.id eq id }.singleOrNull()

    private fun before(
        tx: JdbcTransaction,
        row: ResultRow,
    ): Before =
        Before(
            facts = ExpenseRows.facts(tx, listOf(row[ExpenseTable.id])).single(),
            rate = Rate(row[ExpenseTable.rateMicro], row[ExpenseTable.rateDay]),
            decision = row[ExpenseTable.vatDecision],
        )

    private fun weigh(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        fields: ExpenseFields,
        capturedAt: Instant,
        receipt: ReceiptFacts?,
        before: Before,
    ): Weighed {
        val scales = Scales(rates, tx.categories(), Dubai.today(clock))
        val problems = scales.problems(fields, receiptIsMine = receipt != null)
        if (problems.isNotEmpty()) invalid(problems)
        return scales.weigh(id, me.personId, fields, capturedAt, receipt, before)
    }

    /** The receipt that was named, null when there is none or when it is not of this person. */
    private fun receipt(
        tx: JdbcTransaction,
        me: Sight,
        fields: ExpenseFields,
        expenseId: Uuid,
        saving: Boolean,
    ): ReceiptFacts? {
        val wanted = fields.receiptId ?: return null
        val row =
            ReceiptTable
                .select(ReceiptTable.id, ReceiptTable.expenseId, ReceiptTable.sha256, ReceiptTable.pictureHash)
                .where { (ReceiptTable.id eq wanted) and (ReceiptTable.ownerId eq me.personId) }
                .singleOrNull() ?: return null
        val other = row[ReceiptTable.expenseId]
        if (saving && other != null && other != expenseId) refuse(ProblemCode.receipt_in_use)
        return row.receiptFacts()
    }

    /** Exactly this receipt belongs to the expense afterwards. One that was taken off stays with the person, without an expense. */
    private fun attach(
        wantedId: Uuid?,
        expenseId: Uuid,
    ) {
        ReceiptTable.update({
            (ReceiptTable.expenseId eq expenseId) and
                (if (wantedId == null) Op.TRUE else ReceiptTable.id neq wantedId)
        }) {
            it[ReceiptTable.expenseId] = null
        }
        if (wantedId != null) ReceiptTable.update({ ReceiptTable.id eq wantedId }) { it[ReceiptTable.expenseId] = expenseId }
    }

    private fun UpdateBuilder<*>.write(
        weighed: Weighed,
        now: Instant,
    ) {
        val facts = weighed.facts
        this[ExpenseTable.categoryId] = facts.category?.id
        this[ExpenseTable.merchant] = facts.merchant
        this[ExpenseTable.merchantKey] = MerchantName.key(facts.merchant)
        this[ExpenseTable.spentOn] = facts.spentOn
        this[ExpenseTable.purpose] = facts.purpose
        this[ExpenseTable.attendees] = facts.attendees
        this[ExpenseTable.justification] = facts.justification
        this[ExpenseTable.units] = facts.units
        this[ExpenseTable.paidWith] = facts.paidWith
        this[ExpenseTable.paidInCash] = facts.paidInCash
        this[ExpenseTable.currency] = facts.amount.currency
        this[ExpenseTable.amountMinor] = facts.amount.amount
        this[ExpenseTable.rateMicro] = weighed.rate.micro
        this[ExpenseTable.rateDay] = weighed.rate.day
        this[ExpenseTable.amountFils] = facts.amountAed.amount
        this[ExpenseTable.invoiceKind] = facts.invoice.kind
        this[ExpenseTable.invoiceNumber] = facts.invoice.number
        this[ExpenseTable.invoiceTrn] = facts.invoice.trn
        this[ExpenseTable.invoiceVatMinor] = facts.invoice.vat?.amount
        this[ExpenseTable.vatStatus] = weighed.vat.status
        this[ExpenseTable.vatFils] = weighed.vat.onReceipt.amount
        this[ExpenseTable.reclaimedFils] = weighed.vat.reclaimed.amount
        this[ExpenseTable.vatReasons] = weighed.vat.reasons
        this[ExpenseTable.updatedAt] = now
    }

    private companion object {
        /** Open expenses of one person. The rules look at all of them after every change, so there must be an end. */
        const val MOST_AT_ONCE = 300L
    }
}

/** The version of a claim covers all that stands in it: whoever hands it in sends what they have seen. */
internal fun changed(
    claimId: Uuid,
    now: Instant,
) {
    ClaimTable.update({ ClaimTable.id eq claimId }) {
        it[version] = version + 1
        it[updatedAt] = now
    }
}

/** The expenses of a claim, in the order in which the money was spent. */
internal fun expensesOf(claimId: Uuid): List<Uuid> =
    ExpenseTable
        .select(ExpenseTable.id)
        .where { ExpenseTable.claimId eq claimId }
        .orderBy(ExpenseTable.spentOn)
        .orderBy(ExpenseTable.id)
        .ids()

/** How many expenses this person can still change. */
private fun inTheirHands(personId: Uuid): Long = Findings.withOwner(personId).count()
