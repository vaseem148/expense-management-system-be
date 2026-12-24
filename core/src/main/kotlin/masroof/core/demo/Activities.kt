package masroof.core.demo

import masroof.core.claim.HistoryKind
import masroof.core.money.Money
import masroof.core.money.sum
import kotlin.uuid.Uuid

/** Who did what, told from the books themselves. */
internal fun Books.withActivity(dice: (Array<out Any>) -> Dice): Books {
    val merchants = expenses.associate { it.facts.id to it.facts.merchant }
    val totals =
        expenses.filter { it.facts.claim != null }.groupBy { it.facts.claim!!.claimId }.mapValues { (_, all) ->
            all.map { it.facts.amountAed }.sum()
        }
    val lines = mutableListOf<DemoActivity>()

    fun tell(
        kind: String,
        step: DemoStep,
        about: String?,
        linkKind: String,
        linkId: Uuid,
        amount: Money?,
        owner: Uuid?,
        byItself: Boolean = false,
    ) {
        val id = dice(arrayOf<Any>("activity", kind, linkId, step.at)).id(step.at)
        lines += DemoActivity(id, kind, step.at, step.by.takeIf { !byItself }, owner, about, linkKind, linkId.toString(), amount)
    }

    for (expense in expenses) {
        val facts = expense.facts
        tell(
            "expense_created",
            DemoStep(facts.ownerId, facts.capturedAt),
            facts.merchant,
            "expense",
            facts.id,
            facts.amountAed,
            facts.ownerId,
        )
        expense.decision?.let {
            tell("vat_decided", DemoStep(it.by, it.at), facts.merchant, "expense", facts.id, expense.vat.onReceipt, facts.ownerId)
        }
    }
    for (claim in claims) {
        for (entry in claim.history) {
            val kind = entry.kind.told ?: continue
            tell(
                kind,
                DemoStep(entry.by ?: claim.ownerId, entry.at),
                claim.title,
                "claim",
                claim.id,
                totals[claim.id],
                claim.ownerId,
            )
        }
    }
    for (payment in payments) {
        val facts = payment.facts
        tell(
            "card_paid",
            DemoStep(facts.holderId, payment.at),
            facts.merchant,
            "transaction",
            facts.id,
            facts.billed + payment.fee,
            facts.holderId,
            byItself = true,
        )
        payment.match?.let { match ->
            tell(
                "card_matched",
                DemoStep(match.by ?: facts.holderId, match.at),
                merchants[facts.expenseId] ?: facts.merchant,
                "transaction",
                facts.id,
                facts.billed + payment.fee,
                facts.holderId,
                byItself = match.by == null,
            )
        }
    }
    for (debt in repayments) {
        val merchant = payments.first { it.facts.id == debt.paymentId }.facts.merchant
        tell(
            "card_private",
            DemoStep(debt.personId, debt.createdAt),
            merchant,
            "transaction",
            debt.paymentId,
            debt.amount,
            debt.personId,
        )
        debt.kept?.let { tell("repayment_settled", it, merchant, "transaction", debt.paymentId, debt.amount, debt.personId) }
    }
    for (batch in batches) {
        val total = batch.lines.map { it.gross - it.deducted }.sum()
        tell("payment_created", DemoStep(batch.createdBy, batch.createdAt), null, "payment", batch.id, total, null)
        batch.closed?.let { tell("payment_paid", it, null, "payment", batch.id, total, null) }
    }
    return Books(people, cards, budgets, claims, expenses, payments, batches, repayments, lines.sortedBy(DemoActivity::at))
}

private val HistoryKind.told: String?
    get() =
        when (this) {
            HistoryKind.submitted -> "claim_submitted"
            HistoryKind.withdrawn -> "claim_withdrawn"
            HistoryKind.manager_approved, HistoryKind.finance_approved -> "claim_approved"
            HistoryKind.changes_requested -> "claim_sent_back"
            HistoryKind.rejected -> "claim_rejected"
            HistoryKind.commented -> "claim_commented"
            else -> null
        }
