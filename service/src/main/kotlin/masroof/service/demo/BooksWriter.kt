package masroof.service.demo

import masroof.core.calendar.Dubai
import masroof.core.demo.Books
import masroof.core.demo.DemoActivity
import masroof.core.demo.DemoBatch
import masroof.core.demo.DemoClaim
import masroof.core.demo.DemoExpense
import masroof.core.demo.DemoPayment
import masroof.core.demo.DemoPerson
import masroof.core.demo.DemoRepayment
import masroof.core.expense.MerchantName
import masroof.core.expense.PaidWith
import masroof.core.rule.Finding
import masroof.service.api.ActivityKind
import masroof.service.api.LinkKind
import masroof.service.api.MatchHow
import masroof.service.api.PaymentState
import masroof.service.api.ReadingState
import masroof.service.api.RepaymentState
import masroof.service.api.TransactionState
import masroof.service.db.ActivityTable
import masroof.service.db.BudgetTable
import masroof.service.db.CardTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimEventTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.FindingTable
import masroof.service.db.MatchCandidateTable
import masroof.service.db.NumberKind
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PaymentClaimTable
import masroof.service.db.PaymentLineTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.db.RepaymentPartTable
import masroof.service.db.RepaymentTable
import masroof.service.db.nextNumbers
import masroof.service.drawing.ReceiptArtist
import masroof.service.files.FileType
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.statements.BatchInsertStatement
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.batchInsert
import kotlin.uuid.Uuid

/**
 * Writes the books of a made-up world into the database, as they are. It decides nothing: what a claim may do, what the rules say and which receipt
 * belongs to which payment was worked out by the engine before.
 */
internal class BooksWriter(
    private val tx: JdbcTransaction,
    private val worldId: Uuid,
) {
    /** Everything at once, for a small world. */
    fun write(books: Books) {
        people(books)
        claims(books.claims)
        val numbers = batches(books.batches)
        things(books, books.people.map(DemoPerson::id).toSet())
        money(books)
        activity(books.activity, numbers)
    }

    /** People come first: everything else belongs to somebody. A manager is written before those who report to him. */
    fun people(books: Books) {
        val waiting = books.people.toMutableList()
        while (waiting.isNotEmpty()) {
            val next = waiting.filter { person -> waiting.none { it.id == person.managerId } }
            check(next.isNotEmpty()) { "somebody is the own manager, over some corners" }
            PersonTable.insertAll(next) {
                this[PersonTable.id] = it.id
                this[PersonTable.worldId] = this@BooksWriter.worldId
                this[PersonTable.email] = it.email
                this[PersonTable.name] = it.name.en
                this[PersonTable.nameAr] = it.name.ar
                this[PersonTable.jobTitle] = it.jobTitle.en
                this[PersonTable.jobTitleAr] = it.jobTitle.ar
                this[PersonTable.role] = it.role
                this[PersonTable.grade] = it.grade
                this[PersonTable.departmentId] = it.departmentId
                this[PersonTable.managerId] = it.managerId
                this[PersonTable.iban] = it.iban
                this[PersonTable.createdAt] = it.since
            }
            waiting -= next.toSet()
        }
        CardTable.insertAll(books.cards) {
            this[CardTable.id] = it.id
            this[CardTable.worldId] = this@BooksWriter.worldId
            this[CardTable.holderId] = it.holderId
            this[CardTable.label] = it.label
            this[CardTable.last4] = it.last4
            this[CardTable.monthlyLimitFils] = it.monthlyLimit.amount
        }
        budgets(books)
    }

    fun budgets(books: Books) =
        BudgetTable.insertAll(books.budgets) {
            this[BudgetTable.departmentId] = it.departmentId
            this[BudgetTable.month] = it.month
            this[BudgetTable.worldId] = this@BooksWriter.worldId
            this[BudgetTable.amountFils] = it.amount.amount
        }

    /** Numbers are given in the order in which claims were handed in. */
    fun claims(claims: List<DemoClaim>) {
        val numbers = numbersOf(claims)
        ClaimTable.insertAll(claims) {
            this[ClaimTable.id] = it.id
            this[ClaimTable.worldId] = this@BooksWriter.worldId
            this[ClaimTable.ownerId] = it.ownerId
            this[ClaimTable.number] = numbers[it.id]
            this[ClaimTable.title] = it.title
            this[ClaimTable.state] = it.state
            this[ClaimTable.managerBy] = it.managerStep?.by
            this[ClaimTable.managerAt] = it.managerStep?.at
            this[ClaimTable.financeBy] = it.financeStep?.by
            this[ClaimTable.financeAt] = it.financeStep?.at
            this[ClaimTable.submittedAt] = it.submittedAt
            this[ClaimTable.decidedAt] = it.decidedAt
            this[ClaimTable.createdAt] = it.createdAt
            this[ClaimTable.updatedAt] = it.changedAt
        }
        history(claims)
    }

    /** The numbers of those that were handed in, for the first time. */
    fun numbersOf(claims: List<DemoClaim>): Map<Uuid, String> =
        claims
            .filter { it.firstSubmittedAt != null }
            .sortedBy { it.firstSubmittedAt }
            .groupBy { Dubai.dayOf(it.firstSubmittedAt!!).year }
            .flatMap { (year, some) -> some.map(DemoClaim::id).zip(tx.nextNumbers(NumberKind.claim, year, some.size)) }
            .toMap()

    fun history(claims: List<DemoClaim>) =
        ClaimEventTable.insertAll(claims.flatMap { claim -> claim.history.map { claim.id to it } }) { (claimId, entry) ->
            this[ClaimEventTable.id] = entry.id
            this[ClaimEventTable.claimId] = claimId
            this[ClaimEventTable.kind] = entry.kind
            this[ClaimEventTable.byId] = entry.by
            this[ClaimEventTable.text] = entry.text
            this[ClaimEventTable.at] = entry.at
        }

    /** @return the number of each batch. */
    fun batches(batches: List<DemoBatch>): Map<Uuid, String> {
        val numbers =
            batches
                .sortedBy(DemoBatch::createdAt)
                .groupBy { Dubai.dayOf(it.createdAt).year }
                .flatMap { (year, some) -> some.map(DemoBatch::id).zip(tx.nextNumbers(NumberKind.payment, year, some.size)) }
                .toMap()
        PaymentBatchTable.insertAll(batches) {
            this[PaymentBatchTable.id] = it.id
            this[PaymentBatchTable.worldId] = this@BooksWriter.worldId
            this[PaymentBatchTable.number] = numbers.getValue(it.id)
            this[PaymentBatchTable.state] = if (it.closed == null) PaymentState.ready else PaymentState.paid
            this[PaymentBatchTable.createdBy] = it.createdBy
            this[PaymentBatchTable.createdAt] = it.createdAt
            this[PaymentBatchTable.paidOn] = it.paidOn
            this[PaymentBatchTable.closedBy] = it.closed?.by
            this[PaymentBatchTable.closedAt] = it.closed?.at
        }
        return numbers
    }

    /** What these people have bought: expenses with their receipts, card payments, and what belongs together. */
    fun things(
        books: Books,
        people: Set<Uuid>,
    ) {
        expenses(books.expenses.filter { it.facts.ownerId in people })
        payments(books.payments.filter { it.facts.holderId in people })
    }

    fun expenses(expenses: List<DemoExpense>) {
        ExpenseTable.insertAll(expenses) {
            val facts = it.facts
            this[ExpenseTable.id] = facts.id
            this[ExpenseTable.worldId] = this@BooksWriter.worldId
            this[ExpenseTable.ownerId] = facts.ownerId
            this[ExpenseTable.claimId] = facts.claim?.claimId
            this[ExpenseTable.departmentId] = it.departmentId
            this[ExpenseTable.categoryId] = facts.category?.id
            this[ExpenseTable.merchant] = facts.merchant
            this[ExpenseTable.merchantKey] = MerchantName.key(facts.merchant)
            this[ExpenseTable.spentOn] = facts.spentOn
            this[ExpenseTable.purpose] = facts.purpose
            this[ExpenseTable.attendees] = facts.attendees
            this[ExpenseTable.justification] = facts.justification
            this[ExpenseTable.units] = facts.units
            this[ExpenseTable.paidWith] = facts.paidWith
            this[ExpenseTable.paidInCash] = facts.paidInCash && facts.paidWith == PaidWith.own_money
            this[ExpenseTable.currency] = facts.amount.currency
            this[ExpenseTable.amountMinor] = facts.amount.amount
            this[ExpenseTable.rateMicro] = it.rate.micro
            this[ExpenseTable.rateDay] = it.rate.day
            this[ExpenseTable.amountFils] = facts.amountAed.amount
            this[ExpenseTable.invoiceKind] = facts.invoice.kind
            this[ExpenseTable.invoiceNumber] = facts.invoice.number
            this[ExpenseTable.invoiceTrn] = facts.invoice.trn
            this[ExpenseTable.invoiceVatMinor] = facts.invoice.vat?.amount
            this[ExpenseTable.vatStatus] = it.vat.status
            this[ExpenseTable.vatFils] = it.vat.onReceipt.amount
            this[ExpenseTable.reclaimedFils] = it.vat.reclaimed.amount
            this[ExpenseTable.vatReasons] = it.vat.reasons
            this[ExpenseTable.vatDecision] = it.decision?.decision
            this[ExpenseTable.vatNote] = it.decision?.note
            this[ExpenseTable.vatBy] = it.decision?.by
            this[ExpenseTable.vatAt] = it.decision?.at
            this[ExpenseTable.capturedAt] = facts.capturedAt
            this[ExpenseTable.createdAt] = facts.capturedAt
            this[ExpenseTable.updatedAt] = it.changedAt
        }
        receipts(expenses)
        findings(expenses)
    }

    /** No file is stored: the picture is drawn from this data when somebody looks at it. */
    fun receipts(expenses: List<DemoExpense>) =
        ReceiptTable.insertAll(expenses.filter { it.paper != null }) {
            val paper = it.paper!!
            val type = if (paper.paper == masroof.core.receipt.Paper.page) FileType.PDF else FileType.JPEG
            this[ReceiptTable.id] = it.facts.receipt!!.id
            this[ReceiptTable.worldId] = this@BooksWriter.worldId
            this[ReceiptTable.ownerId] = it.facts.ownerId
            this[ReceiptTable.expenseId] = it.facts.id
            this[ReceiptTable.state] = ReadingState.done
            this[ReceiptTable.mediaType] = type.mediaType
            this[ReceiptTable.sizeBytes] = 0
            this[ReceiptTable.width] = ReceiptArtist.WIDTH
            this[ReceiptTable.height] = ReceiptArtist.heightOf(paper.paper)
            this[ReceiptTable.pages] = 1
            this[ReceiptTable.drawing] = paper
            this[ReceiptTable.reading] = readingOf(it, paper)
            this[ReceiptTable.capturedAt] = it.facts.capturedAt
            this[ReceiptTable.createdAt] = it.facts.capturedAt
        }

    fun findings(expenses: List<DemoExpense>) {
        val lines =
            expenses.flatMap { expense ->
                expense.findings.mapIndexed { index, finding -> Triple(expense.facts.id, index, finding) }
            }
        FindingTable.insertAll(lines) { (expenseId: Uuid, index: Int, finding: Finding) ->
            this[FindingTable.expenseId] = expenseId
            this[FindingTable.position] = index
            this[FindingTable.code] = finding.code
            this[FindingTable.severity] = finding.severity
            this[FindingTable.details] = finding.details
        }
    }

    fun payments(payments: List<DemoPayment>) {
        CardTransactionTable.insertAll(payments) {
            val facts = it.facts
            this[CardTransactionTable.id] = facts.id
            this[CardTransactionTable.worldId] = this@BooksWriter.worldId
            this[CardTransactionTable.cardId] = it.cardId
            this[CardTransactionTable.holderId] = facts.holderId
            this[CardTransactionTable.bankReference] = it.bankReference
            this[CardTransactionTable.merchant] = facts.merchant
            this[CardTransactionTable.merchantKey] = MerchantName.key(facts.merchant)
            this[CardTransactionTable.country] = it.country
            this[CardTransactionTable.happenedOn] = facts.happenedOn
            this[CardTransactionTable.postedOn] = it.postedOn
            this[CardTransactionTable.currency] = facts.amount.currency
            this[CardTransactionTable.amountMinor] = facts.amount.amount
            this[CardTransactionTable.billedFils] = facts.billed.amount
            this[CardTransactionTable.feeFils] = it.fee.amount
            this[CardTransactionTable.state] = stateOf(it)
            this[CardTransactionTable.expenseId] = facts.expenseId
            this[CardTransactionTable.matchHow] =
                it.match?.let { match -> if (match.by == null) MatchHow.by_itself else MatchHow.by_person }
            this[CardTransactionTable.matchScore] = it.match?.score
            this[CardTransactionTable.matchReasons] = it.match?.reasons
            this[CardTransactionTable.matchedBy] = it.match?.by
            this[CardTransactionTable.matchedAt] = it.match?.at
            this[CardTransactionTable.note] = it.note
            this[CardTransactionTable.createdAt] = it.at
        }
        candidates(payments)
    }

    fun candidates(payments: List<DemoPayment>) =
        MatchCandidateTable.insertAll(
            payments.flatMap { payment ->
                payment.candidates.mapIndexed { index, match -> index to match }
            },
        ) { (index, match) ->
            this[MatchCandidateTable.transactionId] = match.paymentId
            this[MatchCandidateTable.expenseId] = match.expenseId
            this[MatchCandidateTable.rank] = index + 1
            this[MatchCandidateTable.score] = match.score
            this[MatchCandidateTable.reasons] = match.reasons
        }

    /** What stands in the batches, and what was kept back from them. */
    fun money(books: Books) {
        lines(books.batches)
        repayments(books.repayments)
    }

    fun lines(batches: List<DemoBatch>) {
        val lines = batches.flatMap { batch -> batch.lines.map { batch.id to it } }
        PaymentLineTable.insertAll(lines) { (batchId, line) ->
            this[PaymentLineTable.batchId] = batchId
            this[PaymentLineTable.worldId] = this@BooksWriter.worldId
            this[PaymentLineTable.personId] = line.personId
            this[PaymentLineTable.payee] = line.payee
            this[PaymentLineTable.iban] = line.iban
            this[PaymentLineTable.grossFils] = line.gross.amount
            this[PaymentLineTable.deductedFils] = line.deducted.amount
        }
        PaymentClaimTable.insertAll(
            lines.flatMap { (batchId, line) ->
                line.claims.map { Triple(batchId, line.personId, it) }
            },
        ) { (batchId, personId, claim) ->
            this[PaymentClaimTable.batchId] = batchId
            this[PaymentClaimTable.personId] = personId
            this[PaymentClaimTable.claimId] = claim.first
            this[PaymentClaimTable.amountFils] = claim.second.amount
        }
    }

    fun repayments(repayments: List<DemoRepayment>) {
        RepaymentTable.insertAll(repayments) {
            this[RepaymentTable.id] = it.id
            this[RepaymentTable.worldId] = this@BooksWriter.worldId
            this[RepaymentTable.personId] = it.personId
            this[RepaymentTable.transactionId] = it.paymentId
            this[RepaymentTable.amountFils] = it.amount.amount
            this[RepaymentTable.settled] = if (it.kept == null) null else RepaymentState.deducted
            this[RepaymentTable.note] = it.note
            this[RepaymentTable.createdAt] = it.createdAt
        }
        keptParts(repayments)
    }

    fun keptParts(repayments: List<DemoRepayment>) =
        RepaymentPartTable.insertAll(repayments.filter { it.kept != null }) {
            this[RepaymentPartTable.id] = Uuid.generateV7()
            this[RepaymentPartTable.repaymentId] = it.id
            this[RepaymentPartTable.personId] = it.personId
            this[RepaymentPartTable.batchId] = it.batchId
            this[RepaymentPartTable.amountFils] = it.amount.amount
            this[RepaymentPartTable.byId] = it.kept!!.by
            this[RepaymentPartTable.at] = it.kept!!.at
        }

    /** `numbers`: of the batches; a payment is told with its number. */
    fun activity(
        lines: List<DemoActivity>,
        numbers: Map<Uuid, String>,
    ) = ActivityTable.insertAll(lines) {
        this[ActivityTable.id] = it.id
        this[ActivityTable.worldId] = this@BooksWriter.worldId
        this[ActivityTable.kind] = ActivityKind.valueOf(it.kind)
        this[ActivityTable.at] = it.at
        this[ActivityTable.byId] = it.by
        this[ActivityTable.ownerId] = it.ownerId
        this[ActivityTable.about] = it.about ?: numbers.getValue(Uuid.parse(it.linkId!!))
        this[ActivityTable.linkKind] = it.linkKind?.let(LinkKind::valueOf)
        this[ActivityTable.linkId] = it.linkId
        this[ActivityTable.amountFils] = it.amount?.amount
    }

    fun stateOf(payment: DemoPayment): TransactionState =
        when {
            payment.match != null -> TransactionState.matched
            payment.facts.isPrivate -> TransactionState.private
            else -> TransactionState.open
        }

    /** Nothing in the books has to be read back: every id and every moment is known before. */
    private fun <T : Table, E> T.insertAll(
        rows: List<E>,
        write: BatchInsertStatement.(E) -> Unit,
    ) {
        if (rows.isNotEmpty()) batchInsert(rows, shouldReturnGeneratedValues = false) { write(it) }
    }
}
