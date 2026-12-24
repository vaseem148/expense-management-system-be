package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import masroof.core.claim.ApprovalStep
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimButton
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.money.Money
import masroof.core.rule.Finding
import masroof.core.rule.FindingCounts
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Serializable
data class NewClaim(
    val title: String,
    val expenseIds: List<Uuid>,
)

@Serializable
data class ClaimUpdate(
    val title: String,
    val expenseIds: List<Uuid>,
    val version: Int,
)

@Serializable
data class ClaimActionRequest(
    val action: ClaimAction,
    val reason: String,
    val version: Int,
)

@Serializable
data class NewComment(
    val text: String,
)

@Serializable
data class ClaimSummary(
    val id: Uuid,
    val number: String?,
    val title: String,
    val state: ClaimState,
    val owner: PersonRef,
    val total: Money,
    val payable: Money,
    val expenses: Int,
    val findings: FindingCounts,
    val submittedAt: Instant?,
    val createdAt: Instant,
    val version: Int,
)

@Serializable
data class HistoryEntry(
    val id: Uuid,
    val kind: HistoryKind,
    val at: Instant,
    val by: PersonRef?,
    val text: String,
)

/** Who has to decide next. Without a person it is anybody in finance. */
@Serializable
data class WaitingFor(
    val step: ApprovalStep,
    val person: PersonRef?,
)

@Serializable
data class ClaimPayment(
    val id: Uuid,
    val number: String,
    val paidOn: LocalDate?,
)

@Serializable
data class Claim(
    val id: Uuid,
    val number: String?,
    val title: String,
    val state: ClaimState,
    val owner: PersonRef,
    val total: Money,
    val payable: Money,
    val findings: FindingCounts,
    val needsFinance: Boolean,
    val waitingFor: WaitingFor?,
    val actions: List<ClaimButton>,
    val expenses: List<Expense>,
    val history: List<HistoryEntry>,
    val payment: ClaimPayment?,
    val submittedAt: Instant?,
    val decidedAt: Instant?,
    val createdAt: Instant,
    val version: Int,
)

@Serializable
data class Approval(
    val claim: ClaimSummary,
    val step: ApprovalStep,
    val managerBy: PersonRef?,
    val clean: Boolean,
    val notable: List<Finding>,
    val categories: List<Uuid>,
)

@Serializable
data class ApprovalPage(
    val items: List<Approval>,
    val page: Int,
    val limit: Int,
    val total: Int,
    val clean: Tally,
)

@Serializable
data class ClaimVersion(
    val id: Uuid,
    val version: Int,
)

@Serializable
data class ApproveTogether(
    val claims: List<ClaimVersion>,
)

@Serializable
data class ApprovalResult(
    val id: Uuid,
    val state: ClaimState,
    val problem: ProblemCode?,
)

@Serializable
data class ApprovedTogether(
    val results: List<ApprovalResult>,
)
