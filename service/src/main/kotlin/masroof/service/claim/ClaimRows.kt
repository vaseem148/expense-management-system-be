package masroof.service.claim

import masroof.core.LocalText
import masroof.core.claim.Actor
import masroof.core.claim.ApprovalStep
import masroof.core.claim.CheckedExpense
import masroof.core.claim.ClaimButton
import masroof.core.claim.ClaimFacts
import masroof.core.claim.ClaimFlow
import masroof.core.money.Money
import masroof.core.rule.FindingCounts
import masroof.service.account.personRefs
import masroof.service.api.Claim
import masroof.service.api.ClaimPayment
import masroof.service.api.ClaimSummary
import masroof.service.api.Expense
import masroof.service.api.HistoryEntry
import masroof.service.api.PersonRef
import masroof.service.api.WaitingFor
import masroof.service.api.fils
import masroof.service.db.ClaimEventTable
import masroof.service.db.ClaimSumView
import masroof.service.db.ClaimTable
import masroof.service.db.CompanyTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PaymentClaimTable
import masroof.service.db.PersonTable
import masroof.service.expense.ExpenseRows
import masroof.service.expense.Sight
import masroof.service.expense.expensesOf
import masroof.service.expense.inOrderOf
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/** Claims as they lie in the database: as lines of a list and as the whole thing. */
object ClaimRows {
    /** A claim with its owner and its sums. */
    internal val everything =
        ClaimTable
            .join(PersonTable, JoinType.INNER, ClaimTable.ownerId, PersonTable.id)
            .join(ClaimSumView, JoinType.INNER, ClaimTable.id, ClaimSumView.claimId)

    private val columns =
        ClaimTable.columns + ClaimSumView.columns +
            listOf(PersonTable.name, PersonTable.nameAr, PersonTable.departmentId, PersonTable.managerId)

    internal fun row(id: Uuid): ResultRow? = everything.select(columns).where { ClaimTable.id eq id }.singleOrNull()

    fun summaries(ids: Collection<Uuid>): List<ClaimSummary> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            everything
                .select(columns)
                .where { ClaimTable.id inList ids }
                .map(::summary)
                .inOrderOf(ids, ClaimSummary::id)
        }

    /** The whole claim, as `viewer` may see it. Whether the viewer may see it at all is decided before. */
    fun detail(
        tx: JdbcTransaction,
        id: Uuid,
        viewer: Sight,
    ): Claim {
        val row = row(id)!!
        val summary = summary(row)
        val expenses = ExpenseRows.details(tx, expensesOf(id), viewer)
        val facts = facts(row, expenses.map { CheckedExpense(it.id, it.findings, it.justification) })
        val flow = tx.claimFlow()
        val events =
            ClaimEventTable
                .selectAll()
                .where { ClaimEventTable.claimId eq id }
                .orderBy(ClaimEventTable.at to SortOrder.DESC, ClaimEventTable.id to SortOrder.DESC)
                .limit(LONGEST_HISTORY)
                .toList()
                .asReversed()
        val people = tx.personRefs(events.mapNotNull { it[ClaimEventTable.byId] } + listOfNotNull(facts.managerId))
        return Claim(
            id = id,
            number = summary.number,
            title = summary.title,
            state = summary.state,
            owner = summary.owner,
            total = summary.total,
            payable = summary.payable,
            findings = summary.findings,
            needsFinance = flow.needsFinance(facts),
            waitingFor =
                flow.waitingFor(facts)?.let { step ->
                    WaitingFor(step, if (step == ApprovalStep.manager) facts.managerId?.let(people::get) else null)
                },
            actions = buttons(flow, facts, row, viewer),
            expenses = expenses,
            history =
                events.map {
                    HistoryEntry(
                        id = it[ClaimEventTable.id],
                        kind = it[ClaimEventTable.kind],
                        at = it[ClaimEventTable.at],
                        by = it[ClaimEventTable.byId]?.let(people::get),
                        text = it[ClaimEventTable.text],
                    )
                },
            payment = payment(id),
            submittedAt = summary.submittedAt,
            decidedAt = row[ClaimTable.decidedAt],
            createdAt = summary.createdAt,
            version = summary.version,
        )
    }

    /** What this person may do now. Nothing at all with a claim of the shared company: it is there to be looked at. */
    private fun buttons(
        flow: ClaimFlow,
        facts: ClaimFacts,
        row: ResultRow,
        viewer: Sight,
    ): List<ClaimButton> =
        if (row[ClaimTable.worldId] != viewer.worldId) emptyList() else flow.buttons(facts, viewer.actor).sorted()

    private fun payment(claimId: Uuid): ClaimPayment? =
        PaymentClaimTable
            .join(PaymentBatchTable, JoinType.INNER, PaymentClaimTable.batchId, PaymentBatchTable.id)
            .select(PaymentBatchTable.id, PaymentBatchTable.number, PaymentBatchTable.paidOn)
            .where { (PaymentClaimTable.claimId eq claimId) and (PaymentClaimTable.live eq true) }
            .singleOrNull()
            ?.let { ClaimPayment(it[PaymentBatchTable.id], it[PaymentBatchTable.number], it[PaymentBatchTable.paidOn]) }

    internal fun facts(
        row: ResultRow,
        expenses: List<CheckedExpense>,
    ): ClaimFacts =
        ClaimFacts(
            state = row[ClaimTable.state],
            ownerId = row[ClaimTable.ownerId],
            managerId = row[PersonTable.managerId],
            total = row[ClaimSumView.totalFils].fils(),
            payable = row[ClaimSumView.payableFils].fils(),
            expenses = expenses,
            managerStepBy = row[ClaimTable.managerBy],
            wasSubmitted = row[ClaimTable.number] != null,
        )

    internal fun summary(row: ResultRow): ClaimSummary =
        ClaimSummary(
            id = row[ClaimTable.id],
            number = row[ClaimTable.number],
            title = row[ClaimTable.title],
            state = row[ClaimTable.state],
            owner =
                PersonRef(
                    row[ClaimTable.ownerId],
                    LocalText(row[PersonTable.name], row[PersonTable.nameAr]),
                    row[PersonTable.departmentId],
                ),
            total = row[ClaimSumView.totalFils].fils(),
            payable = row[ClaimSumView.payableFils].fils(),
            expenses = row[ClaimSumView.lines],
            findings = FindingCounts(row[ClaimSumView.stops], row[ClaimSumView.warns], row[ClaimSumView.informs]),
            submittedAt = row[ClaimTable.submittedAt],
            createdAt = row[ClaimTable.createdAt],
            version = row[ClaimTable.version],
        )

    /** A history longer than that is a conversation; the contract shows its latest 500 lines. */
    private const val LONGEST_HISTORY = 500
}

/** The way of a claim with the threshold of this company. */
internal fun JdbcTransaction.claimFlow(): ClaimFlow =
    ClaimFlow(Money.aed(CompanyTable.select(CompanyTable.financeAboveFils).single()[CompanyTable.financeAboveFils]))

internal val Sight.actor: Actor get() = Actor(personId, role)
