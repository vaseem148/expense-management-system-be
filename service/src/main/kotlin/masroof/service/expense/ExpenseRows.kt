package masroof.service.expense

import masroof.core.LocalText
import masroof.core.claim.ClaimState
import masroof.core.expense.Category
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.InClaim
import masroof.core.expense.Invoice
import masroof.core.expense.ReceiptFacts
import masroof.core.money.Money
import masroof.core.rule.Finding
import masroof.core.rule.FindingCounts
import masroof.service.account.personRefs
import masroof.service.api.ClaimRef
import masroof.service.api.Expense
import masroof.service.api.ExpenseSummary
import masroof.service.api.PersonRef
import masroof.service.api.VatDecided
import masroof.service.api.VatView
import masroof.service.api.fils
import masroof.service.db.CardTransactionTable
import masroof.service.db.CategoryTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.FindingTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/**
 * Expenses as they lie in the database, in the three shapes that the program needs: as facts for the engine, as lines of a list and as the
 * whole thing. Each takes a list of ids, answers in the same order and asks the database once, however long the list is.
 */
object ExpenseRows {
    /** An expense with its owner, its claim, its receipt and its card payment: at most one of each. */
    internal val everything =
        ExpenseTable
            .join(PersonTable, JoinType.INNER, ExpenseTable.ownerId, PersonTable.id)
            .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)
            .join(ReceiptTable, JoinType.LEFT, ExpenseTable.id, ReceiptTable.expenseId)
            .join(CardTransactionTable, JoinType.LEFT, ExpenseTable.id, CardTransactionTable.expenseId)

    // Named one by one: the drawing and the reading of a receipt are long and belong to somebody else.
    private val columns =
        ExpenseTable.columns +
            listOf(PersonTable.name, PersonTable.nameAr, PersonTable.departmentId) +
            listOf(ClaimTable.number, ClaimTable.title, ClaimTable.state, ClaimTable.submittedAt) +
            listOf(ReceiptTable.id, ReceiptTable.sha256, ReceiptTable.pictureHash, CardTransactionTable.id)

    /** What the engine wants to know: for the rules, the VAT and the matching. */
    fun facts(
        tx: JdbcTransaction,
        ids: Collection<Uuid>,
    ): List<ExpenseFacts> {
        if (ids.isEmpty()) return emptyList()
        val categories = tx.categories()
        return tx.rows(ids).map { it.facts(categories) }.inOrderOf(ids, ExpenseFacts::id)
    }

    /** Lines of a list. */
    fun summaries(
        tx: JdbcTransaction,
        ids: Collection<Uuid>,
    ): List<ExpenseSummary> {
        if (ids.isEmpty()) return emptyList()
        val counts = tx.findingCounts(ids)
        return tx
            .rows(ids)
            .map { row ->
                ExpenseSummary(
                    id = row[ExpenseTable.id],
                    owner = row.owner(),
                    merchant = row[ExpenseTable.merchant],
                    spentOn = row[ExpenseTable.spentOn],
                    amount = row.amount(),
                    amountAed = row[ExpenseTable.amountFils].fils(),
                    categoryId = row[ExpenseTable.categoryId],
                    paidWith = row[ExpenseTable.paidWith],
                    claim = row.claim(),
                    findings = counts[row[ExpenseTable.id]] ?: FindingCounts(),
                    vatStatus = row[ExpenseTable.vatStatus],
                    receiptId = row.getOrNull(ReceiptTable.id),
                    createdAt = row[ExpenseTable.createdAt],
                    version = row[ExpenseTable.version],
                )
            }.inOrderOf(ids, ExpenseSummary::id)
    }

    /** Everything about these expenses, as `viewer` may see it. Whether the viewer may see them at all is decided before (see [Sight]). */
    fun details(
        tx: JdbcTransaction,
        ids: Collection<Uuid>,
        viewer: Sight,
    ): List<Expense> {
        if (ids.isEmpty()) return emptyList()
        val rows = tx.rows(ids)
        val findings = tx.findings(ids)
        val deciders = tx.personRefs(rows.mapNotNull { it[ExpenseTable.vatBy] })
        // A finding may speak of an expense of somebody else ("the same receipt was handed in by a colleague").
        val visible = viewer.peopleInSight(tx, findings.values.flatten().flatMap { it.speaksOf })
        return rows
            .map { row ->
                row.expense(
                    findings = findings[row[ExpenseTable.id]].orEmpty().map { it.seenBy(visible::contains) },
                    decider = row[ExpenseTable.vatBy]?.let(deciders::get),
                    viewer = viewer,
                )
            }.inOrderOf(ids, Expense::id)
    }

    private fun JdbcTransaction.rows(ids: Collection<Uuid>): List<ResultRow> =
        everything.select(columns).where { ExpenseTable.id inList ids }.toList()

    private fun ResultRow.expense(
        findings: List<Finding>,
        decider: PersonRef?,
        viewer: Sight,
    ): Expense {
        val claim = claim()
        val withOwner = claim == null || claim.state.isWithOwner
        return Expense(
            id = this[ExpenseTable.id],
            owner = owner(),
            merchant = this[ExpenseTable.merchant],
            spentOn = this[ExpenseTable.spentOn],
            amount = amount(),
            categoryId = this[ExpenseTable.categoryId],
            purpose = this[ExpenseTable.purpose],
            paidWith = this[ExpenseTable.paidWith],
            paidInCash = this[ExpenseTable.paidInCash],
            units = this[ExpenseTable.units],
            attendees = this[ExpenseTable.attendees],
            invoice = invoice(),
            justification = this[ExpenseTable.justification],
            receiptId = getOrNull(ReceiptTable.id),
            amountAed = this[ExpenseTable.amountFils].fils(),
            rateMicro = this[ExpenseTable.rateMicro],
            rateDay = this[ExpenseTable.rateDay],
            vat =
                VatView(
                    status = this[ExpenseTable.vatStatus],
                    onReceipt = this[ExpenseTable.vatFils].fils(),
                    reclaimed = this[ExpenseTable.reclaimedFils].fils(),
                    reasons = this[ExpenseTable.vatReasons],
                    decision =
                        decider?.let {
                            VatDecided(
                                this[ExpenseTable.vatDecision]!!,
                                this[ExpenseTable.vatNote]!!,
                                it,
                                this[ExpenseTable.vatAt]!!,
                            )
                        },
                ),
            findings = findings,
            claim = claim,
            transactionId = getOrNull(CardTransactionTable.id),
            editable = this[ExpenseTable.ownerId] == viewer.personId && withOwner,
            capturedAt = this[ExpenseTable.capturedAt],
            createdAt = this[ExpenseTable.createdAt],
            updatedAt = this[ExpenseTable.updatedAt],
            version = this[ExpenseTable.version],
        )
    }

    private fun ResultRow.facts(categories: Map<Uuid, Category>): ExpenseFacts =
        ExpenseFacts(
            id = this[ExpenseTable.id],
            ownerId = this[ExpenseTable.ownerId],
            merchant = this[ExpenseTable.merchant],
            spentOn = this[ExpenseTable.spentOn],
            amount = amount(),
            amountAed = this[ExpenseTable.amountFils].fils(),
            category = this[ExpenseTable.categoryId]?.let(categories::get),
            capturedAt = this[ExpenseTable.capturedAt],
            purpose = this[ExpenseTable.purpose],
            paidWith = this[ExpenseTable.paidWith],
            paidInCash = this[ExpenseTable.paidInCash],
            units = this[ExpenseTable.units],
            attendees = this[ExpenseTable.attendees],
            invoice = invoice(),
            justification = this[ExpenseTable.justification],
            receipt = receiptFacts(),
            claim =
                claim()?.let {
                    InClaim(it.id, it.number, it.state, this[ClaimTable.submittedAt].takeIf { _ -> it.state != ClaimState.draft })
                },
            transactionId = getOrNull(CardTransactionTable.id),
        )

    private fun ResultRow.owner(): PersonRef =
        PersonRef(
            this[ExpenseTable.ownerId],
            LocalText(this[PersonTable.name], this[PersonTable.nameAr]),
            this[PersonTable.departmentId],
        )

    private fun ResultRow.claim(): ClaimRef? =
        this[ExpenseTable.claimId]?.let { ClaimRef(it, this[ClaimTable.number], this[ClaimTable.title], this[ClaimTable.state]) }

    private fun ResultRow.amount(): Money = Money(this[ExpenseTable.amountMinor], this[ExpenseTable.currency])

    private fun ResultRow.invoice(): Invoice =
        Invoice(
            kind = this[ExpenseTable.invoiceKind],
            number = this[ExpenseTable.invoiceNumber],
            trn = this[ExpenseTable.invoiceTrn],
            vat = this[ExpenseTable.invoiceVatMinor]?.let { Money(it, this[ExpenseTable.currency]) },
        )
}

/** What the rules compare of a receipt. Drawn receipts of the demo history have neither a file nor a picture. */
internal fun ResultRow.receiptFacts(): ReceiptFacts? =
    getOrNull(ReceiptTable.id)?.let { id ->
        ReceiptFacts(id, this[ReceiptTable.sha256]?.toHexString(), this[ReceiptTable.pictureHash])
    }

/** The kinds of expense by id. One that the engine does not know is treated like "something else". */
internal fun JdbcTransaction.categories(): Map<Uuid, Category> =
    CategoryTable.selectAll().associate { row ->
        val code = CategoryCode.entries.firstOrNull { it.name == row[CategoryTable.code] } ?: CategoryCode.other
        row[CategoryTable.id] to Category(row[CategoryTable.id], code)
    }

/** What the rules said, by expense. */
internal fun JdbcTransaction.findings(ids: Collection<Uuid>): Map<Uuid, List<Finding>> =
    if (ids.isEmpty()) {
        emptyMap()
    } else {
        FindingTable
            .selectAll()
            .where { FindingTable.expenseId inList ids }
            .orderBy(FindingTable.position)
            .groupBy(
                { it[FindingTable.expenseId] },
            ) { Finding(it[FindingTable.code], it[FindingTable.severity], it[FindingTable.details]) }
    }

internal fun JdbcTransaction.findingCounts(ids: Collection<Uuid>): Map<Uuid, FindingCounts> =
    findings(ids).mapValues { FindingCounts.of(it.value) }

/** Puts rows into the order in which they were asked for; one that has gone in between is left out. */
internal fun <T> List<T>.inOrderOf(
    ids: Collection<Uuid>,
    id: (T) -> Uuid,
): List<T> {
    val byId = associateBy(id)
    return ids.mapNotNull(byId::get)
}

internal fun Query.ids(): List<Uuid> = map { it[ExpenseTable.id] }
