package masroof.core.claim

import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.core.rule.Finding
import kotlin.uuid.Uuid

/** `closed`: approved, and nothing to pay back because all of it was on a company card. */
enum class ClaimState {
    draft,
    submitted,
    finance_review,
    changes_requested,
    approved,
    in_payment,
    paid,
    closed,
    rejected,
    ;

    /** The owner may change it: its title, its expenses, and what stands in them. */
    val isWithOwner: Boolean get() = this == draft || this == changes_requested

    /** Somebody has it on the table. */
    val isWaiting: Boolean get() = this == submitted || this == finance_review

    /** Approved, whatever happened with the money since. */
    val isApproved: Boolean get() = this == approved || this == in_payment || this == paid || this == closed
}

/** What people do with a claim. The batches of finance do the rest (`PaymentStep`). */
enum class ClaimAction { submit, withdraw, approve, request_changes, reject }

/** What a payment batch does with its claims. */
enum class PaymentStep { put_into_batch, batch_cancelled, batch_paid }

/** The buttons of a claim: the actions, and what is only possible with a claim that is still in the hands of its owner. */
enum class ClaimButton { edit, delete, submit, withdraw, approve, request_changes, reject }

enum class ApprovalStep { manager, finance }

/** What is written into the history of a claim. */
enum class HistoryKind {
    created,
    submitted,
    withdrawn,
    manager_approved,
    finance_approved,
    changes_requested,
    rejected,
    commented,
    in_payment,
    payment_cancelled,
    paid,
    closed,
}

/** Why an action is refused; the names are the problem codes of the contract. */
enum class Refusal { forbidden, wrong_state, own_claim, empty_claim, stopped_by_rules, justification_needed }

/** An expense of the claim, as far as handing in and approving are concerned. */
data class CheckedExpense(
    val id: Uuid,
    val findings: List<Finding>,
    val justification: String,
)

data class ClaimFacts(
    val state: ClaimState,
    val ownerId: Uuid,
    /** The manager of the owner. Null for the managing partner: that claim goes straight to finance. */
    val managerId: Uuid?,
    /** Everything in it, in dirhams. */
    val total: Money,
    /** What was paid with own money, in dirhams. */
    val payable: Money,
    val expenses: List<CheckedExpense>,
    /** Who took the step of the manager in this round; the step of finance needs somebody else. Null again when a claim is handed in again. */
    val managerStepBy: Uuid? = null,
    /** It has a number, so it was handed in at least once and stays for ever. */
    val wasSubmitted: Boolean = false,
)

/** Somebody who wants to do something with a claim. */
data class Actor(
    val id: Uuid,
    val role: Role,
)
