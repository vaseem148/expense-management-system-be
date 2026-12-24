package masroof.service.demo

import masroof.core.demo.Books
import masroof.core.demo.DemoActivity
import masroof.core.demo.DemoBatch
import masroof.core.demo.DemoClaim
import masroof.core.demo.DemoEntry
import masroof.core.demo.DemoExpense
import masroof.core.demo.DemoPayment
import masroof.core.demo.DemoRepayment
import masroof.service.api.MatchHow
import masroof.service.api.PaymentState
import masroof.service.api.RepaymentState
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.FindingTable
import masroof.service.db.MatchCandidateTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.RepaymentTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

/** What is new in a list of rows, and what stands there in another way than before. */
private class Change<T>(
    before: List<T>,
    after: List<T>,
    id: (T) -> Uuid,
) {
    private val known = before.associateBy(id)
    val new: List<T> = after.filter { id(it) !in known }
    val changed: List<Pair<T, T>> = after.mapNotNull { row -> known[id(row)]?.takeIf { it != row }?.let { it to row } }
    val gone: List<Uuid> = (known.keys - after.map(id).toSet()).toList()
}

/** Writes what has happened between two moments. Rows that say the same as before are not touched. */
internal fun BooksWriter.goOn(
    before: Books,
    after: Books,
) {
    val budgets = after.budgets - before.budgets.toSet()
    budgets(Books(after.people, budgets = budgets))

    val claims = Change(before.claims, after.claims, DemoClaim::id)
    claims(claims.new)
    change(claims.changed)

    val expenses = Change(before.expenses, after.expenses) { it.facts.id }
    expenses(expenses.new)
    changeExpenses(expenses.changed)
    // A draft that nobody handed in: its receipts went into the next one.
    ClaimTable.deleteWhere { (id inList claims.gone) and number.isNull() }

    val payments = Change(before.payments, after.payments) { it.facts.id }
    payments(payments.new)
    changePayments(payments.changed)

    val batches = Change(before.batches, after.batches, DemoBatch::id)
    val numbers = batches(batches.new)
    lines(batches.new)
    for ((_, batch) in batches.changed) {
        PaymentBatchTable.update({ PaymentBatchTable.id eq batch.id }) {
            it[state] = PaymentState.paid
            it[paidOn] = batch.paidOn
            it[closedBy] = batch.closed?.by
            it[closedAt] = batch.closed?.at
            it[version] = version + 1
        }
    }

    val repayments = Change(before.repayments, after.repayments, DemoRepayment::id)
    repayments(repayments.new)
    keptParts(repayments.changed.map { it.second })
    RepaymentTable.update({ RepaymentTable.id inList repayments.changed.map { it.second.id } }) {
        it[settled] = RepaymentState.deducted
        it[version] = version + 1
    }

    val told = before.activity.map(DemoActivity::id).toSet()
    activity(after.activity.filter { it.id !in told }, numbers + numbersOf(batches.changed.map { it.second.id }))
}

private fun BooksWriter.change(claims: List<Pair<DemoClaim, DemoClaim>>) {
    val numbers = numbersOf(claims.filter { (before, _) -> before.firstSubmittedAt == null }.map { it.second })
    for ((_, claim) in claims) {
        ClaimTable.update({ ClaimTable.id eq claim.id }) {
            numbers[claim.id]?.let { number -> it[ClaimTable.number] = number }
            it[title] = claim.title
            it[state] = claim.state
            it[managerBy] = claim.managerStep?.by
            it[managerAt] = claim.managerStep?.at
            it[financeBy] = claim.financeStep?.by
            it[financeAt] = claim.financeStep?.at
            it[submittedAt] = claim.submittedAt
            it[decidedAt] = claim.decidedAt
            it[updatedAt] = claim.changedAt
            it[version] = version + 1
        }
    }
    history(
        claims.map { (before, after) ->
            val told = before.history.map(DemoEntry::id).toSet()
            after.copy(history = after.history.filter { it.id !in told })
        },
    )
}

private fun BooksWriter.changeExpenses(expenses: List<Pair<DemoExpense, DemoExpense>>) {
    for ((_, expense) in expenses) {
        val facts = expense.facts
        ExpenseTable.update({ ExpenseTable.id eq facts.id }) {
            it[claimId] = facts.claim?.claimId
            it[justification] = facts.justification
            it[invoiceKind] = facts.invoice.kind
            it[invoiceNumber] = facts.invoice.number
            it[invoiceTrn] = facts.invoice.trn
            it[invoiceVatMinor] = facts.invoice.vat?.amount
            it[vatStatus] = expense.vat.status
            it[vatFils] = expense.vat.onReceipt.amount
            it[reclaimedFils] = expense.vat.reclaimed.amount
            it[vatReasons] = expense.vat.reasons
            it[vatDecision] = expense.decision?.decision
            it[vatNote] = expense.decision?.note
            it[vatBy] = expense.decision?.by
            it[vatAt] = expense.decision?.at
            it[updatedAt] = expense.changedAt
            it[version] = version + 1
        }
    }
    receipts(expenses.filter { (before, after) -> before.paper == null && after.paper != null }.map { it.second })
    val other = expenses.filter { (before, after) -> before.findings != after.findings }.map { it.second }
    FindingTable.deleteWhere { expenseId inList other.map { it.facts.id } }
    findings(other)
}

private fun BooksWriter.changePayments(payments: List<Pair<DemoPayment, DemoPayment>>) {
    for ((_, payment) in payments) {
        CardTransactionTable.update({ CardTransactionTable.id eq payment.facts.id }) {
            it[state] = stateOf(payment)
            it[postedOn] = payment.postedOn
            it[expenseId] = payment.facts.expenseId
            it[matchHow] = payment.match?.let { match -> if (match.by == null) MatchHow.by_itself else MatchHow.by_person }
            it[matchScore] = payment.match?.score
            it[matchReasons] = payment.match?.reasons
            it[matchedBy] = payment.match?.by
            it[matchedAt] = payment.match?.at
            it[note] = payment.note
            it[version] = version + 1
        }
    }
    val other = payments.filter { (before, after) -> before.candidates != after.candidates }.map { it.second }
    MatchCandidateTable.deleteWhere { transactionId inList other.map { it.facts.id } }
    candidates(other)
}

private fun numbersOf(batches: List<Uuid>): Map<Uuid, String> =
    PaymentBatchTable
        .select(PaymentBatchTable.id, PaymentBatchTable.number)
        .where { PaymentBatchTable.id inList batches }
        .associate { it[PaymentBatchTable.id] to it[PaymentBatchTable.number] }
