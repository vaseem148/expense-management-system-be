package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import masroof.core.calendar.Dubai
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimFlow
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Invoice
import masroof.core.match.Matching
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.mulDiv
import masroof.core.rule.CardPaymentFacts
import masroof.core.rule.Elsewhere
import masroof.core.rule.Finding
import masroof.core.rule.Severity
import masroof.core.rule.Spender
import masroof.core.vat.Vat
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Turns what people have bought and done into books: what the rules, the matching and the VAT say about it at one moment. The company and the small
 * worlds of the visitors are both kept here, and both ask the same rules as the program.
 */
internal class Ledger(
    private val ground: Ground,
    private val now: Instant,
    /** Everybody with everything they bought. */
    entries: Map<Member, List<Entry>>,
) {
    val today: LocalDate = Dubai.dayOf(now)
    val flow = ClaimFlow(ground.financeAbove)
    private val usual = UsualAmounts()

    /** Those that became an expense: no receipt was lost, nothing was private. */
    val captured: Map<Member, List<Entry>> =
        entries.mapValues { (_, all) ->
            all
                .filter {
                    !it.purchase.receiptIsLost && !it.purchase.isPrivate && it.purchase.capturedAt <= now
                }.sortedBy { it.purchase.capturedAt }
        }

    /** Those that the bank has reported. */
    val reported: Map<Member, List<Entry>> =
        entries.mapValues { (_, all) ->
            all.filter {
                it.purchase.byCard &&
                    it.reportedAt <= now
            }
        }

    // ---------------------------------------------------------------- the rules

    /** What the rules say about these expenses of a person at that moment, with everything that is known then. */
    private fun check(
        member: Member,
        facts: List<ExpenseFacts>,
        at: Instant,
    ): Map<Uuid, List<Finding>> {
        val day = Dubai.dayOf(at)
        val from = ground.rules.looksBackTo(facts, day)
        val ids = facts.map(ExpenseFacts::id).toSet()
        val others =
            captured
                .getValue(member)
                .filter { it.id !in ids && it.purchase.capturedAt <= at && it.purchase.day >= from }
                .map { other -> other.facts.copy(claim = other.course?.takeIf { it.standing.submittedAt != null }?.inClaim()) }
        val paid = reported.getValue(member).filter { it.reportedAt <= at && it.purchase.day >= from }.map(::payment)
        return ground.rules.check(facts, Spender(member.id, member.grade), day, Elsewhere(others, paid, usual.on(day, member)))
    }

    /**
     * Hands a claim in for the first time. Whatever the rules stop stays behind, for what they warn about the owner has to have a word. Nothing happens
     * when nothing is left.
     */
    fun handIn(
        course: Course,
        at: Instant,
        reason: (Entry, Finding) -> String,
    ) {
        while (true) {
            val findings = check(course.owner, course.entries.map(Entry::facts), at)
            course.entries.forEach { it.findings = findings.getValue(it.id) }
            val stopped = course.entries.filter { entry -> entry.findings.any { it.severity == Severity.stop } }
            if (stopped.isEmpty()) break
            stopped.forEach { it.course = null }
            course.entries -= stopped.toSet()
        }
        if (course.entries.isEmpty()) return
        for ((entry, finding) in course.warnings) entry.justification = reason(entry, finding)
        course.act(at, course.owner, ClaimAction.submit)
        course.entries.forEach { usual.add(course.owner, it.facts, at) }
    }

    // ---------------------------------------------------------------- the cards

    /** The bank has a rate of its own, a little above the published one. */
    fun billed(entry: Entry): Money {
        val published = entry.rate.toAed(entry.paid)
        return if (entry.paid.currency ==
            Currency.AED
        ) {
            published
        } else {
            Money.aed(mulDiv(published.amount, 1_004L + entry.paid.amount % 9, 1_000))
        }
    }

    private fun payment(entry: Entry): CardPaymentFacts {
        val spent = entry.purchase
        val expenseId = entry.id.takeIf { entry.matchAt(now) != null }
        return CardPaymentFacts(
            entry.paymentId,
            entry.owner.id,
            spent.shop.bank,
            spent.day,
            entry.paid,
            billed(entry),
            expenseId,
            spent.isPrivate,
        )
    }

    fun payments(debts: List<Debt>): List<DemoPayment> {
        val private = debts.associateBy(Debt::entry)
        return reported.flatMap { (member, all) ->
            val unpinned = captured.getValue(member).filter { it.matchAt(now) == null }.map(Entry::facts)
            all.map { entry ->
                val debt = private[entry]
                val facts = payment(entry).copy(isPrivate = debt != null)
                val isOpen = facts.expenseId == null && debt == null
                val posted = entry.purchase.day.plus(1 + (entry.paid.amount % 3).toInt(), DateTimeUnit.DAY)
                DemoPayment(
                    facts = facts,
                    cardId = member.cardId,
                    bankReference = entry.bankReference,
                    country = entry.purchase.shop.country,
                    postedOn = posted.takeIf { it <= today },
                    fee =
                        if (entry.paid.currency ==
                            Currency.AED
                        ) {
                            Money.zero()
                        } else {
                            Money.aed(mulDiv(facts.billed.amount, BANK_FEE, 1_000))
                        },
                    match = entry.matchAt(now),
                    candidates = if (isOpen) Matching.candidates(facts, unpinned) else emptyList(),
                    note = debt?.note.orEmpty(),
                    at = entry.reportedAt,
                )
            }
        }
    }

    // ---------------------------------------------------------------- the books

    fun expenses(decision: (Entry) -> DemoVatDecision?): List<DemoExpense> =
        captured.flatMap { (member, all) ->
            val (settled, open) = all.partition { it.course?.standing?.submittedAt != null }
            val written = open.associateWith(::asItStands)
            val findings =
                open
                    .groupBy(Entry::course)
                    .flatMap { (course, some) ->
                        val facts = some.map(written::getValue)
                        (if (course == null) facts.map(::listOf) else listOf(facts)).flatMap { check(member, it, now).entries }
                    }.associate { it.key to it.value }
            settled.map { book(it, it.facts, it.findings, decision(it)) } +
                open.map { book(it, written.getValue(it), findings.getValue(it.id), null) }
        }

    /** While nobody has found the receipt there is only what the person has typed. */
    private fun asItStands(entry: Entry): ExpenseFacts =
        if (entry.purchase.receiptIsLate) entry.facts.copy(receipt = null, invoice = Invoice.none) else entry.facts

    private fun book(
        entry: Entry,
        facts: ExpenseFacts,
        findings: List<Finding>,
        decision: DemoVatDecision?,
    ): DemoExpense {
        val whole =
            facts.copy(
                claim = entry.course?.inClaim(),
                justification = entry.justification,
                transactionId = entry.paymentId.takeIf { entry.matchAt(now) != null },
            )
        return DemoExpense(
            facts = whole,
            departmentId = entry.owner.team.id,
            rate = entry.rate,
            vat = Vat.judge(whole, entry.rate, decision?.decision),
            decision = decision,
            findings = findings,
            paper =
                entry.purchase.bill.paper
                    .takeIf { facts.receipt != null },
            changedAt = listOfNotNull(facts.capturedAt, entry.course?.standing?.submittedAt, decision?.at).max(),
        )
    }

    private companion object {
        /** What the bank takes for a payment in foreign money, in thousandths. */
        const val BANK_FEE = 23L
    }
}

/** Private spending with a company card: money that somebody owes the company. */
internal class Debt(
    val entry: Entry,
    val id: Uuid,
    val amount: Money,
    val at: Instant,
    val note: String,
) {
    var keptIn: DemoBatch? = null

    fun book() =
        DemoRepayment(
            id,
            entry.owner.id,
            entry.paymentId,
            amount,
            at,
            note,
            keptIn?.id,
            keptIn?.let {
                DemoStep(it.createdBy, it.createdAt)
            },
        )
}

internal fun Course.book(): DemoClaim =
    with(standing) { DemoClaim(id, owner.id, title, state, submittedAt, managerStep, financeStep, decidedAt, createdAt, history) }

internal fun Member.book(since: Instant) = DemoPerson(id, email, name, jobTitle, role, grade, team.id, managerId, iban, since)

internal fun Member.cardBook(): DemoCard? = card?.let { DemoCard(cardId, id, it.label, it.last4, Money.aed(it.limit)) }
