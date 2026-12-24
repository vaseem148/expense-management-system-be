package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import masroof.core.money.Money
import kotlin.time.Instant
import kotlin.uuid.Uuid

enum class PaymentState { ready, paid, cancelled }

@Serializable
data class PayableClaim(
    val claim: ClaimRef,
    val payable: Money,
)

/** Everything that one person gets, or the reason why it cannot be paid by the one who asks. */
@Serializable
data class Payable(
    val person: PersonRef,
    val claims: List<PayableClaim>,
    val gross: Money,
    val deducted: Money,
    val net: Money,
    val problem: ProblemCode?,
)

@Serializable
data class PayableList(
    val items: List<Payable>,
    val total: Money,
)

@Serializable
data class NewPayment(
    val claimIds: List<Uuid>,
)

enum class PaymentAction { paid, cancel }

@Serializable
data class PaymentActionRequest(
    val action: PaymentAction,
    val paidOn: LocalDate?,
    val reason: String,
    val version: Int,
)

@Serializable
data class PaymentLine(
    val person: PersonRef,
    val ibanEnd: String,
    val claims: List<ClaimRef>,
    val gross: Money,
    val deducted: Money,
    val net: Money,
)

@Serializable
data class PaymentSummary(
    val id: Uuid,
    val number: String,
    val state: PaymentState,
    val people: Int,
    val total: Money,
    val createdBy: PersonRef,
    val createdAt: Instant,
    val paidOn: LocalDate?,
    val version: Int,
)

@Serializable
data class Payment(
    val id: Uuid,
    val number: String,
    val state: PaymentState,
    val total: Money,
    val lines: List<PaymentLine>,
    val createdBy: PersonRef,
    val createdAt: Instant,
    val paidOn: LocalDate?,
    val cancelReason: String,
    val actions: List<PaymentAction>,
    val version: Int,
)
