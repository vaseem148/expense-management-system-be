package masroof.core.demo

import kotlinx.datetime.LocalDate
import masroof.core.LocalText
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.core.match.Match
import masroof.core.match.MatchReason
import masroof.core.money.Money
import masroof.core.money.Rate
import masroof.core.receipt.PrintedReceipt
import masroof.core.rule.CardPaymentFacts
import masroof.core.rule.Finding
import masroof.core.vat.VatDecision
import masroof.core.vat.VatJudgement
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Everything of a made-up world at one moment, as the database keeps it. Nothing in here is decided later: whoever writes it only writes. */
class Books(
    val people: List<DemoPerson>,
    val cards: List<DemoCard> = emptyList(),
    val budgets: List<DemoBudget> = emptyList(),
    val claims: List<DemoClaim> = emptyList(),
    val expenses: List<DemoExpense> = emptyList(),
    val payments: List<DemoPayment> = emptyList(),
    val batches: List<DemoBatch> = emptyList(),
    val repayments: List<DemoRepayment> = emptyList(),
    val activity: List<DemoActivity> = emptyList(),
)

data class DemoPerson(
    val id: Uuid,
    val email: String,
    val name: LocalText,
    val jobTitle: LocalText,
    val role: Role,
    val grade: Grade,
    val departmentId: Uuid,
    val managerId: Uuid?,
    val iban: String?,
    val since: Instant,
)

data class DemoCard(
    val id: Uuid,
    val holderId: Uuid,
    val label: String,
    val last4: String,
    val monthlyLimit: Money,
)

data class DemoBudget(
    val departmentId: Uuid,
    /** The first day of the month. */
    val month: LocalDate,
    val amount: Money,
)

/** Who took a step, and when. */
data class DemoStep(
    val by: Uuid,
    val at: Instant,
)

data class DemoEntry(
    val id: Uuid,
    val kind: HistoryKind,
    val by: Uuid?,
    val at: Instant,
    val text: String = "",
)

/** The number is not in here: it is given in the order in which claims were handed in, by the counter that everybody uses. */
data class DemoClaim(
    val id: Uuid,
    val ownerId: Uuid,
    val title: String,
    val state: ClaimState,
    val submittedAt: Instant?,
    val managerStep: DemoStep?,
    val financeStep: DemoStep?,
    val decidedAt: Instant?,
    val createdAt: Instant,
    val history: List<DemoEntry>,
) {
    val changedAt: Instant get() = history.maxOfOrNull(DemoEntry::at) ?: createdAt

    /** When it got its number. */
    val firstSubmittedAt: Instant? get() = history.firstOrNull { it.kind == HistoryKind.submitted }?.at
}

data class DemoVatDecision(
    val decision: VatDecision,
    val note: String,
    val by: Uuid,
    val at: Instant,
)

data class DemoExpense(
    val facts: ExpenseFacts,
    val departmentId: Uuid,
    val rate: Rate,
    val vat: VatJudgement,
    val decision: DemoVatDecision?,
    val findings: List<Finding>,
    /** The receipt as data. It is drawn when somebody looks at it. */
    val paper: PrintedReceipt?,
    val changedAt: Instant,
)

data class DemoMatch(
    /** Null: the program found the pair by itself. */
    val by: Uuid?,
    val at: Instant,
    val score: Int,
    val reasons: List<MatchReason>,
)

data class DemoPayment(
    val facts: CardPaymentFacts,
    val cardId: Uuid,
    val bankReference: String,
    val country: String?,
    val postedOn: LocalDate?,
    val fee: Money,
    val match: DemoMatch?,
    /** The best first; only for payments without a receipt. */
    val candidates: List<Match>,
    val note: String,
    val at: Instant,
)

data class DemoLine(
    val personId: Uuid,
    val payee: String,
    val iban: String,
    val deducted: Money,
    val claims: List<Pair<Uuid, Money>>,
) {
    val gross: Money get() = Money.aed(claims.sumOf { it.second.amount })
}

data class DemoBatch(
    val id: Uuid,
    val createdBy: Uuid,
    val createdAt: Instant,
    val paidOn: LocalDate?,
    val closed: DemoStep?,
    val lines: List<DemoLine>,
)

data class DemoRepayment(
    val id: Uuid,
    val personId: Uuid,
    val paymentId: Uuid,
    val amount: Money,
    val createdAt: Instant,
    val note: String,
    /** The batch that kept it back, null while it is owed. */
    val batchId: Uuid?,
    val kept: DemoStep?,
)

data class DemoActivity(
    val id: Uuid,
    /** One of the kinds of the contract. */
    val kind: String,
    val at: Instant,
    val by: Uuid?,
    val ownerId: Uuid?,
    /** Null for a payment: its number is its name, and that is given when it is written down. */
    val about: String?,
    val linkKind: String?,
    val linkId: String?,
    val amount: Money?,
)
