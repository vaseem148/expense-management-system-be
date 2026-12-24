package masroof.core.demo

import masroof.core.claim.Actor
import masroof.core.claim.CheckedExpense
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimFacts
import masroof.core.claim.ClaimFlow
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.claim.Outcome
import masroof.core.claim.PaymentStep
import masroof.core.expense.Category
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.InClaim
import masroof.core.expense.PaidWith
import masroof.core.expense.ReceiptFacts
import masroof.core.expense.Role
import masroof.core.match.Matching
import masroof.core.money.Money
import masroof.core.money.Rate
import masroof.core.money.sum
import masroof.core.rule.CardPaymentFacts
import masroof.core.rule.Finding
import masroof.core.rule.Severity
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A purchase in the books of a person: the receipt and what was written about it. */
internal class Entry(
    val purchase: Purchase,
    val rate: Rate,
    dice: Dice,
    /** When somebody pins the receipt to the card payment, if the program is not sure enough to do it by itself; null when nobody does. */
    private val pinnedBy: DemoStep?,
) {
    val owner: Member = purchase.member

    /** When the bank reports it, if it was paid with a card. */
    val reportedAt: Instant = purchase.at + dice.between(4, 75).minutes
    val paymentId: Uuid = dice.id(reportedAt)
    val bankReference: String =
        "CB" +
            paymentId
                .toHexString()
                .takeLast(16)
                .uppercase()
    val receiptId: Uuid = dice.id(purchase.capturedAt)

    /** As it was captured. */
    val facts: ExpenseFacts =
        ExpenseFacts(
            id = dice.id(purchase.capturedAt),
            ownerId = owner.id,
            merchant = purchase.shop.name,
            spentOn = purchase.day,
            amount = purchase.bill.total,
            amountAed = rate.toAed(purchase.bill.total),
            category = Category(fixedId(FIRST_CATEGORY + purchase.category.ordinal), purchase.category),
            capturedAt = purchase.capturedAt,
            purpose = purchase.purpose,
            paidWith = if (purchase.byCard) PaidWith.company_card else PaidWith.own_money,
            paidInCash = purchase.inCash,
            units = purchase.units,
            attendees = purchase.attendees,
            invoice = purchase.bill.invoice,
            receipt = ReceiptFacts(receiptId),
        )
    val id: Uuid get() = facts.id

    /** What was taken from the card: the bill, and what was put on top for the waiter. */
    val paid: Money = purchase.bill.total + Money(purchase.tip, purchase.bill.total.currency)

    /** The pair of payment and receipt, once the program or a person has found it. */
    private val match: DemoMatch? by lazy {
        if (!purchase.byCard || purchase.receiptIsLost || purchase.isPrivate) return@lazy null
        val payment = CardPaymentFacts(paymentId, owner.id, purchase.shop.bank, purchase.day, paid, rate.toAed(paid))
        val fit = Matching.compare(payment, facts) ?: return@lazy null
        when {
            purchase.tip == 0L && fit.score >= SURE -> {
                DemoMatch(
                    null,
                    maxOf(purchase.capturedAt, reportedAt) + 1.minutes,
                    fit.score,
                    fit.reasons,
                )
            }

            pinnedBy != null -> {
                DemoMatch(pinnedBy.by, pinnedBy.at, fit.score, fit.reasons)
            }

            else -> {
                null
            }
        }
    }

    fun matchAt(moment: Instant): DemoMatch? = match?.takeIf { it.at <= moment }

    var course: Course? = null
    var justification: String = ""

    /** What the rules said when the claim was handed in. */
    var findings: List<Finding> = emptyList()

    private companion object {
        const val FIRST_CATEGORY = 301

        /** From this score on the program pins a pair by itself. */
        const val SURE = 90
    }
}

/** How a claim stands from a moment on. */
internal class Standing(
    val state: ClaimState,
    val submittedAt: Instant? = null,
    val managerStep: DemoStep? = null,
    val financeStep: DemoStep? = null,
    val decidedAt: Instant? = null,
)

/** The way of one claim. Every step is taken by the same `ClaimFlow` as everywhere, so the story cannot tell what the program would not allow. */
internal class Course(
    val owner: Member,
    val title: String,
    val createdAt: Instant,
    /** When it is handed in for the first time. */
    val plannedAt: Instant,
    var entries: List<Entry>,
    private val flow: ClaimFlow,
    private val dice: Dice,
) {
    val id: Uuid = dice.id(createdAt)
    val history = mutableListOf(DemoEntry(dice.id(createdAt), HistoryKind.created, owner.id, createdAt))
    var standing = Standing(ClaimState.draft)
        private set

    val total: Money get() = entries.map { it.facts.amountAed }.sum()
    val payable: Money get() = entries.filter { it.facts.paidWith == PaidWith.own_money }.map { it.facts.amountAed }.sum()
    val warnings: List<Pair<Entry, Finding>>
        get() = entries.flatMap { entry -> entry.findings.filter { it.severity == Severity.warn }.map { entry to it } }

    fun act(
        at: Instant,
        by: Member,
        action: ClaimAction,
        text: String = "",
    ) {
        val moved = flow.act(facts(), action, Actor(by.id, by.role)).allowed("$action by ${by.name.en}")
        val step = DemoStep(by.id, at)
        val byFinance = by.role == Role.finance && standing.state == ClaimState.finance_review
        val fresh = Standing(moved.state, at)
        standing =
            when {
                moved.newRound -> fresh
                action == ClaimAction.approve && !byFinance -> with(standing, moved.state, managerStep = step, decidedAt = at)
                action == ClaimAction.approve -> with(standing, moved.state, financeStep = step, decidedAt = at)
                else -> with(standing, moved.state, decidedAt = at)
            }
        write(at, by, moved.history, text)
    }

    fun pay(
        at: Instant,
        by: Member,
        step: PaymentStep,
    ) {
        val moved = flow.pay(standing.state, owner.id, step, by.id).allowed("$step by ${by.name.en}")
        standing = with(standing, moved.state)
        write(at, by, moved.history, "")
    }

    /** The moment from which it is only a matter of paying it. */
    val approvedAt: Instant? get() = standing.decidedAt?.takeIf { standing.state.isApproved }

    fun inClaim(): InClaim = InClaim(id, number = null, state = standing.state, submittedAt = standing.submittedAt)

    private fun facts() =
        ClaimFacts(
            state = standing.state,
            ownerId = owner.id,
            managerId = owner.managerId,
            total = total,
            payable = payable,
            expenses = entries.map { CheckedExpense(it.id, it.findings, it.justification) },
            managerStepBy = standing.managerStep?.by,
            wasSubmitted = history.any { it.kind == HistoryKind.submitted },
        )

    private fun Outcome.allowed(what: String): Outcome.Moved =
        this as? Outcome.Moved ?: error("$title of ${owner.name.en}, ${standing.state}: $what is refused, $this")

    private fun with(
        last: Standing,
        state: ClaimState,
        managerStep: DemoStep? = last.managerStep,
        financeStep: DemoStep? = last.financeStep,
        decidedAt: Instant? = last.decidedAt,
    ) = Standing(state, last.submittedAt, managerStep, financeStep, decidedAt.takeIf { state != ClaimState.finance_review })

    private fun write(
        at: Instant,
        by: Member,
        kinds: List<HistoryKind>,
        text: String,
    ) {
        kinds.forEachIndexed { index, kind ->
            val moment = at + index.milliseconds
            history += DemoEntry(dice.id(moment), kind, by.id, moment, if (index == 0) text else "")
        }
    }
}
