package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import masroof.core.match.MatchReason
import masroof.core.money.Money
import kotlin.uuid.Uuid

@Serializable
enum class TransactionState { open, matched, private }

enum class MatchHow { by_itself, by_person }

@Serializable
data class CardRef(
    val id: Uuid,
    val label: String,
    val last4: String,
    val holder: PersonRef,
)

@Serializable
data class Card(
    val card: CardRef,
    val monthlyLimit: Money,
    val spent: Money,
    val open: Tally,
)

@Serializable
data class CardList(
    val items: List<Card>,
)

@Serializable
data class Suggestion(
    val expense: ExpenseSummary,
    val score: Int,
    val reasons: List<MatchReason>,
)

@Serializable
data class TransactionMatch(
    val expense: ExpenseSummary,
    val how: MatchHow,
    val score: Int?,
    val reasons: List<MatchReason>,
)

@Serializable
data class Transaction(
    val id: Uuid,
    val card: CardRef,
    val merchant: String,
    val country: String?,
    val happenedOn: LocalDate,
    val postedOn: LocalDate?,
    val amount: Money,
    val billed: Money,
    val fee: Money,
    val state: TransactionState,
    val match: TransactionMatch?,
    val suggestion: Suggestion?,
    val note: String,
    val demoShared: Boolean,
    val version: Int,
)

@Serializable
enum class TransactionAction {
    @SerialName("match")
    match,

    @SerialName("unmatch")
    unmatch,

    /** "Not this one": the pair is never suggested again. */
    @SerialName("refuse")
    refuse,

    @SerialName("private")
    private,

    @SerialName("not_private")
    not_private,
}

@Serializable
data class TransactionDetail(
    val transaction: Transaction,
    val candidates: List<Suggestion>,
    val actions: List<TransactionAction>,
)

@Serializable
data class TransactionActionRequest(
    val action: TransactionAction,
    val expenseId: Uuid?,
    val note: String,
    val version: Int,
)

@Serializable
data class TransactionPage(
    val items: List<Transaction>,
    val page: Int,
    val limit: Int,
    val total: Int,
    val open: Tally,
    val suggested: Int,
)

enum class RepaymentState { open, deducted, transferred, waived }

@Serializable
data class Repayment(
    val id: Uuid,
    val person: PersonRef,
    val transactionId: Uuid,
    val merchant: String,
    val happenedOn: LocalDate,
    val amount: Money,
    val open: Money,
    val state: RepaymentState,
    val note: String,
    val demoShared: Boolean,
    val version: Int,
)

@Serializable
data class RepaymentPage(
    val items: List<Repayment>,
    val page: Int,
    val limit: Int,
    val total: Int,
    val open: Money,
)

/** The ways that finance chooses; a deduction happens with a payment. */
enum class SettleHow { transferred, waived }

@Serializable
data class SettleRequest(
    val how: SettleHow,
    val note: String,
    val version: Int,
)
