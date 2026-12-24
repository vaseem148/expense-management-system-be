package masroof.core.rule

import kotlinx.datetime.daysUntil
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.PaidWith
import masroof.core.match.MatchReasonCode
import masroof.core.match.Matching
import kotlin.math.abs
import kotlin.uuid.Uuid

/**
 * Expenses that are claimed as own money although a company card has paid them. The open payments of this person are matched with everything
 * of the person that has no payment yet; so a payment that belongs to another receipt does not make a second purchase suspicious.
 */
internal fun paymentsClaimedAsOwnMoney(
    scene: Scene,
    days: Int,
): Map<Uuid, FindingDetails> {
    val payments = scene.elsewhere.payments.filter { it.holderId == scene.spender.id && it.expenseId == null && !it.isPrivate }
    if (payments.isEmpty() || scene.claim.none { it.paidWith == PaidWith.own_money }) return emptyMap()
    val expenses = scene.own.filter { it.transactionId == null }
    val byId = expenses.associateBy(ExpenseFacts::id)
    val paymentById = payments.associateBy(CardPaymentFacts::id)
    return Matching
        .assign(payments, expenses)
        .filter { match ->
            match.reasons.none {
                it.code == MatchReasonCode.amount_differs ||
                    it.code == MatchReasonCode.other_merchant
            }
        }.mapNotNull { match ->
            val expense = byId.getValue(match.expenseId)
            val payment = paymentById.getValue(match.paymentId)
            val near = abs(payment.happenedOn.daysUntil(expense.spentOn)) <= days
            if (expense.paidWith != PaidWith.own_money || !near) return@mapNotNull null
            expense.id to FindingDetails(transactionId = payment.id, day = payment.happenedOn, amount = payment.amount)
        }.toMap()
}
