package masroof.core.claim

import masroof.core.claim.ClaimAction.approve
import masroof.core.claim.ClaimAction.reject
import masroof.core.claim.ClaimAction.request_changes
import masroof.core.claim.ClaimAction.submit
import masroof.core.claim.ClaimAction.withdraw
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.core.rule.Finding
import masroof.core.rule.Severity
import kotlin.uuid.Uuid

sealed interface Outcome {
    /**
     * The claim moves to `state`; `history` is written down in this order.
     *
     * `step` is the step that this approval took: write down who took it. When a claim is handed in or taken back, a new round begins, and whoever
     * approved in the last round is forgotten (`newRound`).
     */
    data class Moved(
        val state: ClaimState,
        val history: List<HistoryKind>,
        val step: ApprovalStep? = null,
        val newRound: Boolean = false,
    ) : Outcome

    /** `expenseIds`: the expenses that are in the way. */
    data class Refused(
        val why: Refusal,
        val expenseIds: List<Uuid> = emptyList(),
    ) : Outcome
}

/**
 * The way of a claim: the only place that knows which step follows which, and who may take it.
 *
 * | from | action | who | to |
 * |---|---|---|---|
 * | draft, changes_requested | submit | owner | submitted; without a manager finance_review |
 * | submitted, finance_review | withdraw | owner | draft |
 * | submitted | approve | manager | finance_review above the threshold, else approved or closed |
 * | finance_review | approve | finance | approved or closed |
 * | submitted | request_changes, reject | manager | changes_requested, rejected |
 * | finance_review | request_changes, reject | finance | changes_requested, rejected |
 *
 * What is not in the table is not possible. The rest of the way is made by the payment batches: approved, in_payment, paid (and back to
 * approved when a batch is cancelled). paid, closed and rejected are the ends.
 *
 * Nobody ever decides about the own claim, whatever the role, and nobody takes both steps of one claim. Finance also takes the step
 * of the manager when there is none any more: a claim never waits for somebody who does not exist.
 */
class ClaimFlow(
    /** Above this sum finance approves after the manager. */
    private val financeAbove: Money = Money.aed(500_000),
) {
    fun act(
        claim: ClaimFacts,
        action: ClaimAction,
        by: Actor,
    ): Outcome {
        val isOwner = by.id == claim.ownerId
        return when (action) {
            submit, withdraw -> {
                when {
                    !isOwner -> {
                        Outcome.Refused(Refusal.forbidden)
                    }

                    action == submit && claim.state.isWithOwner -> {
                        handIn(claim)
                    }

                    action == withdraw && claim.state.isWaiting -> {
                        Outcome.Moved(
                            ClaimState.draft,
                            listOf(HistoryKind.withdrawn),
                            newRound = true,
                        )
                    }

                    else -> {
                        Outcome.Refused(Refusal.wrong_state)
                    }
                }
            }

            approve, request_changes, reject -> {
                val step = waitingFor(claim)
                when {
                    isOwner -> Outcome.Refused(Refusal.own_claim)
                    step == null -> Outcome.Refused(Refusal.wrong_state)
                    !mayTake(step, claim, by) -> Outcome.Refused(Refusal.forbidden)
                    action == approve -> approve(claim, step)
                    action == reject -> Outcome.Moved(ClaimState.rejected, listOf(HistoryKind.rejected))
                    else -> Outcome.Moved(ClaimState.changes_requested, listOf(HistoryKind.changes_requested))
                }
            }
        }
    }

    /** What a payment batch does with a claim. `by` is the person in finance who presses the button; nobody pays the own claim. */
    fun pay(
        state: ClaimState,
        ownerId: Uuid,
        step: PaymentStep,
        by: Uuid,
    ): Outcome {
        val (from, to, history) =
            when (step) {
                PaymentStep.put_into_batch -> Triple(ClaimState.approved, ClaimState.in_payment, HistoryKind.in_payment)
                PaymentStep.batch_cancelled -> Triple(ClaimState.in_payment, ClaimState.approved, HistoryKind.payment_cancelled)
                PaymentStep.batch_paid -> Triple(ClaimState.in_payment, ClaimState.paid, HistoryKind.paid)
            }
        return when {
            step == PaymentStep.put_into_batch && by == ownerId -> Outcome.Refused(Refusal.own_claim)
            state != from -> Outcome.Refused(Refusal.wrong_state)
            else -> Outcome.Moved(to, listOf(history))
        }
    }

    /**
     * What this person may do now. Approving and handing in are offered also when a rule will stop them: the answer then says which
     * expense is in the way. An empty claim cannot be handed in.
     */
    fun buttons(
        claim: ClaimFacts,
        by: Actor,
    ): Set<ClaimButton> {
        if (by.id == claim.ownerId) {
            return setOfNotNull(
                ClaimButton.edit.takeIf { claim.state.isWithOwner },
                ClaimButton.delete.takeIf { claim.state == ClaimState.draft && !claim.wasSubmitted },
                ClaimButton.submit.takeIf { claim.state.isWithOwner && claim.expenses.isNotEmpty() },
                ClaimButton.withdraw.takeIf { claim.state.isWaiting },
            )
        }
        val step = waitingFor(claim) ?: return emptySet()
        return if (mayTake(
                step,
                claim,
                by,
            )
        ) {
            setOf(ClaimButton.approve, ClaimButton.request_changes, ClaimButton.reject)
        } else {
            emptySet()
        }
    }

    /** Whether finance has to approve, after the manager or instead of one. */
    fun needsFinance(claim: ClaimFacts): Boolean = claim.managerId == null || claim.total > financeAbove

    /** Whose turn it is; null when it is the owner's or nobody's. */
    fun waitingFor(claim: ClaimFacts): ApprovalStep? =
        when (claim.state) {
            ClaimState.submitted -> if (claim.managerId == null) ApprovalStep.finance else ApprovalStep.manager
            ClaimState.finance_review -> ApprovalStep.finance
            else -> null
        }

    private fun handIn(claim: ClaimFacts): Outcome {
        val stopped = claim.expenses.filter { it.has(Severity.stop) }
        val unexplained = claim.expenses.filter { it.has(Severity.warn) && it.justification.isBlank() }
        return when {
            claim.expenses.isEmpty() -> {
                Outcome.Refused(Refusal.empty_claim)
            }

            stopped.isNotEmpty() -> {
                Outcome.Refused(Refusal.stopped_by_rules, stopped.map(CheckedExpense::id))
            }

            unexplained.isNotEmpty() -> {
                Outcome.Refused(Refusal.justification_needed, unexplained.map(CheckedExpense::id))
            }

            else -> {
                Outcome.Moved(
                    state = if (claim.managerId == null) ClaimState.finance_review else ClaimState.submitted,
                    history = listOf(HistoryKind.submitted),
                    newRound = true,
                )
            }
        }
    }

    private fun approve(
        claim: ClaimFacts,
        step: ApprovalStep,
    ): Outcome {
        val stopped = claim.expenses.filter { it.has(Severity.stop) }
        if (claim.expenses.isEmpty()) return Outcome.Refused(Refusal.empty_claim)
        if (stopped.isNotEmpty()) return Outcome.Refused(Refusal.stopped_by_rules, stopped.map(CheckedExpense::id))
        val done = if (step == ApprovalStep.manager) HistoryKind.manager_approved else HistoryKind.finance_approved
        return when {
            step == ApprovalStep.manager && needsFinance(claim) -> Outcome.Moved(ClaimState.finance_review, listOf(done), step)
            claim.payable.amount > 0 -> Outcome.Moved(ClaimState.approved, listOf(done), step)
            else -> Outcome.Moved(ClaimState.closed, listOf(done, HistoryKind.closed), step)
        }
    }

    private fun mayTake(
        step: ApprovalStep,
        claim: ClaimFacts,
        by: Actor,
    ): Boolean =
        by.id != claim.ownerId &&
            when (step) {
                ApprovalStep.manager -> by.id == claim.managerId
                ApprovalStep.finance -> by.role == Role.finance && by.id != claim.managerStepBy
            }

    private fun CheckedExpense.has(severity: Severity): Boolean =
        findings.any { finding: Finding -> finding.severity == severity }
}
