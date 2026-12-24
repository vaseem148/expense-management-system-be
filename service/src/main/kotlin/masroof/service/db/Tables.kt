package masroof.service.db

import kotlinx.serialization.json.JsonObject
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.expense.CategoryUnit
import masroof.core.expense.Grade
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.match.MatchReason
import masroof.core.money.Currency
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PrintedReceipt
import masroof.core.rule.FindingCode
import masroof.core.rule.FindingDetails
import masroof.core.rule.RuleCode
import masroof.core.rule.RuleSettings
import masroof.core.rule.Severity
import masroof.core.vat.VatDecision
import masroof.core.vat.VatReason
import masroof.core.vat.VatStatus
import masroof.service.api.ActivityKind
import masroof.service.api.Client
import masroof.service.api.LinkKind
import masroof.service.api.MatchHow
import masroof.service.api.PaymentState
import masroof.service.api.Reading
import masroof.service.api.ReadingState
import masroof.service.api.RepaymentState
import masroof.service.api.TransactionState
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.datetime.date
import org.jetbrains.exposed.v1.json.jsonb

/*
 * The tables of V1__schema.sql for Kotlin. Flyway owns the schema; nothing here creates or changes a table. SchemaTest compares
 * both, so a column that is missing or misspelt here fails there.
 */

enum class WorldKind { company, visitor }

/** The company, or the copy that one visitor of the demo writes in. */
object WorldTable : Table("world") {
    val id = uuid("id")
    val kind = code<WorldKind>("kind")
    val createdAt = moment("created_at")
    val endsAt = moment("ends_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

object CompanyTable : Table("company") {
    val id = integer("id")
    val name = text("name")
    val nameAr = text("name_ar")
    val trn = text("trn")
    val financeAboveFils = long("finance_above_fils")
    override val primaryKey = PrimaryKey(id)
}

object DepartmentTable : Table("department") {
    val id = uuid("id")
    val code = text("code")
    val name = text("name")
    val nameAr = text("name_ar")
    val position = integer("position")
    override val primaryKey = PrimaryKey(id)
}

object PersonTable : Table("person") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val email = text("email")
    val name = text("name")
    val nameAr = text("name_ar")
    val jobTitle = text("job_title")
    val jobTitleAr = text("job_title_ar")
    val role = code<Role>("role")
    val grade = code<Grade>("grade")
    val departmentId = uuid("department_id")
    val managerId = uuid("manager_id").nullable()
    val iban = text("iban").nullable()
    val passwordHash = text("password_hash").nullable()
    val active = bool("active").default(true)
    val version = integer("version").default(1)
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(id)
}

object SessionTable : Table("session") {
    val id = uuid("id")
    val personId = uuid("person_id")
    val client = code<Client>("client")
    val createdAt = moment("created_at")
    val lastUsedAt = moment("last_used_at")
    val expiresAt = moment("expires_at")
    val revokedAt = moment("revoked_at").nullable()
    override val primaryKey = PrimaryKey(id)
}

object RefreshTokenTable : Table("refresh_token") {
    val hash = binary("hash")
    val sessionId = uuid("session_id")
    val createdAt = moment("created_at")
    val usedAt = moment("used_at").nullable()
    override val primaryKey = PrimaryKey(hash)
}

object RateWindowTable : Table("rate_window") {
    val key = text("key")
    val startsAt = moment("starts_at")
    val hits = integer("hits")
    override val primaryKey = PrimaryKey(key, startsAt)
}

object IdempotentRequestTable : Table("idempotent_request") {
    val personId = uuid("person_id")
    val key = uuid("key")
    val requestHash = binary("request_hash")
    val status = integer("status").nullable()
    val response = text("response").nullable()
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(personId, key)
}

object CategoryTable : Table("category") {
    val id = uuid("id")

    /** The name of a CategoryCode; text, so that a company can add one that the engine does not know. */
    val code = text("code")
    val name = text("name")
    val nameAr = text("name_ar")
    val unit = code<CategoryUnit>("unit")
    val position = integer("position")
    override val primaryKey = PrimaryKey(id)
}

object RuleTable : Table("rule") {
    val code = code<RuleCode>("code")
    val worldId = uuid("world_id")
    val active = bool("active")
    val severity = code<Severity>("severity")
    val settings = jsonb<RuleSettings>("settings", StoredJson)
    val version = integer("version").default(1)
    val updatedAt = moment("updated_at")
    val updatedBy = uuid("updated_by").nullable()
    override val primaryKey = PrimaryKey(code, worldId)
}

object BudgetTable : Table("budget") {
    val departmentId = uuid("department_id")

    /** The first day of the month. */
    val month = date("month")
    val worldId = uuid("world_id")
    val amountFils = long("amount_fils")
    val version = integer("version").default(1)
    override val primaryKey = PrimaryKey(departmentId, month, worldId)
}

object ClaimTable : Table("claim") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val ownerId = uuid("owner_id")
    val number = text("number").nullable()
    val title = text("title")
    val state = code<ClaimState>("state").default(ClaimState.draft)
    val managerBy = uuid("manager_by").nullable()
    val managerAt = moment("manager_at").nullable()
    val financeBy = uuid("finance_by").nullable()
    val financeAt = moment("finance_at").nullable()
    val submittedAt = moment("submitted_at").nullable()
    val decidedAt = moment("decided_at").nullable()
    val version = integer("version").default(1)
    val createdAt = moment("created_at")
    val updatedAt = moment("updated_at")
    override val primaryKey = PrimaryKey(id)
}

object ClaimEventTable : Table("claim_event") {
    val id = uuid("id").databaseGenerated()
    val claimId = uuid("claim_id")
    val kind = code<HistoryKind>("kind")
    val byId = uuid("by_id").nullable()
    val text = text("text").default("")
    val at = moment("at")
    override val primaryKey = PrimaryKey(id)
}

object ExpenseTable : Table("expense") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val ownerId = uuid("owner_id")
    val claimId = uuid("claim_id").nullable()
    val departmentId = uuid("department_id")
    val categoryId = uuid("category_id").nullable()
    val merchant = text("merchant")
    val merchantKey = text("merchant_key")
    val spentOn = date("spent_on")
    val purpose = text("purpose")
    val attendees = text("attendees")
    val justification = text("justification")
    val units = integer("units")
    val paidWith = code<PaidWith>("paid_with")
    val paidInCash = bool("paid_in_cash")
    val currency = code<Currency>("currency")
    val amountMinor = long("amount_minor")
    val rateMicro = long("rate_micro")
    val rateDay = date("rate_day")
    val amountFils = long("amount_fils")
    val invoiceKind = code<InvoiceKind>("invoice_kind")
    val invoiceNumber = text("invoice_number")
    val invoiceTrn = text("invoice_trn")
    val invoiceVatMinor = long("invoice_vat_minor").nullable()
    val vatStatus = code<VatStatus>("vat_status")
    val vatFils = long("vat_fils")
    val reclaimedFils = long("reclaimed_fils")
    val vatReasons = jsonb<List<VatReason>>("vat_reasons", StoredJson)
    val vatDecision = code<VatDecision>("vat_decision").nullable()
    val vatNote = text("vat_note").nullable()
    val vatBy = uuid("vat_by").nullable()
    val vatAt = moment("vat_at").nullable()
    val version = integer("version").default(1)
    val capturedAt = moment("captured_at")
    val createdAt = moment("created_at")
    val updatedAt = moment("updated_at")
    override val primaryKey = PrimaryKey(id)
}

object FindingTable : Table("finding") {
    val expenseId = uuid("expense_id")
    val position = integer("position")
    val code = code<FindingCode>("code")
    val severity = code<Severity>("severity")
    val details = jsonb<FindingDetails>("details", StoredJson)
    override val primaryKey = PrimaryKey(expenseId, position)
}

object ReceiptTable : Table("receipt") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val ownerId = uuid("owner_id")
    val expenseId = uuid("expense_id").nullable()
    val state = code<ReadingState>("state")
    val mediaType = text("media_type")
    val sizeBytes = integer("size_bytes")
    val width = integer("width")
    val height = integer("height")
    val pages = integer("pages")
    val sample = text("sample").nullable()
    val sha256 = binary("sha256").nullable()
    val pictureHash = pictureHash("picture_hash").nullable()
    val drawing = jsonb<PrintedReceipt>("drawing", StoredJson).nullable()
    val fileKey = text("file_key").nullable()
    val reading = jsonb<Reading>("reading", StoredJson).nullable()
    val queuedAt = moment("queued_at").nullable()
    val attempts = integer("attempts").default(0)
    val leaseUntil = moment("lease_until").nullable()
    val capturedAt = moment("captured_at")
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(id)
}

object StoredFileTable : Table("stored_file") {
    val key = text("key")
    val bytes = binary("bytes")
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(key)
}

object CardTable : Table("card") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val holderId = uuid("holder_id")
    val label = text("label")
    val last4 = text("last4")
    val monthlyLimitFils = long("monthly_limit_fils")
    override val primaryKey = PrimaryKey(id)
}

object CardTransactionTable : Table("card_transaction") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val cardId = uuid("card_id")
    val holderId = uuid("holder_id")
    val bankReference = text("bank_reference")
    val merchant = text("merchant")
    val merchantKey = text("merchant_key")
    val country = text("country").nullable()
    val happenedOn = date("happened_on")
    val postedOn = date("posted_on").nullable()
    val currency = code<Currency>("currency")
    val amountMinor = long("amount_minor")
    val billedFils = long("billed_fils")
    val feeFils = long("fee_fils")
    val state = code<TransactionState>("state")
    val expenseId = uuid("expense_id").nullable()
    val matchHow = code<MatchHow>("match_how").nullable()
    val matchScore = integer("match_score").nullable()
    val matchReasons = jsonb<List<MatchReason>>("match_reasons", StoredJson).nullable()
    val matchedBy = uuid("matched_by").nullable()
    val matchedAt = moment("matched_at").nullable()
    val note = text("note").default("")
    val version = integer("version").default(1)
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(id)
}

object MatchCandidateTable : Table("match_candidate") {
    val transactionId = uuid("transaction_id")
    val expenseId = uuid("expense_id")

    /** 1 is the suggestion. */
    val rank = integer("rank")
    val score = integer("score")
    val reasons = jsonb<List<MatchReason>>("reasons", StoredJson)
    override val primaryKey = PrimaryKey(transactionId, rank)
}

/** Pairs that somebody took apart or refused; the program never suggests them again. */
object RefusedPairTable : Table("refused_pair") {
    val transactionId = uuid("transaction_id")
    val expenseId = uuid("expense_id")
    val byId = uuid("by_id")
    val at = moment("at")
    override val primaryKey = PrimaryKey(transactionId, expenseId)
}

object PaymentBatchTable : Table("payment_batch") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val number = text("number")
    val state = code<PaymentState>("state")
    val createdBy = uuid("created_by")
    val createdAt = moment("created_at")
    val paidOn = date("paid_on").nullable()
    val closedBy = uuid("closed_by").nullable()
    val closedAt = moment("closed_at").nullable()
    val cancelReason = text("cancel_reason").default("")
    val version = integer("version").default(1)
    override val primaryKey = PrimaryKey(id)
}

object PaymentLineTable : Table("payment_line") {
    val batchId = uuid("batch_id")
    val worldId = uuid("world_id")
    val personId = uuid("person_id")
    val payee = text("payee")
    val iban = text("iban")
    val grossFils = long("gross_fils")
    val deductedFils = long("deducted_fils")
    override val primaryKey = PrimaryKey(batchId, personId)
}

object PaymentClaimTable : Table("payment_claim") {
    val batchId = uuid("batch_id")
    val personId = uuid("person_id")
    val claimId = uuid("claim_id")
    val amountFils = long("amount_fils")
    val live = bool("live").default(true)
    override val primaryKey = PrimaryKey(batchId, claimId)
}

object RepaymentTable : Table("repayment") {
    val id = uuid("id")
    val worldId = uuid("world_id")
    val personId = uuid("person_id")
    val transactionId = uuid("transaction_id")
    val amountFils = long("amount_fils")

    /** How it was settled, null while something is owed. */
    val settled = code<RepaymentState>("settled").nullable()
    val note = text("note").default("")
    val version = integer("version").default(1)
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(id)
}

object RepaymentPartTable : Table("repayment_part") {
    val id = uuid("id").databaseGenerated()
    val repaymentId = uuid("repayment_id")
    val personId = uuid("person_id")
    val batchId = uuid("batch_id").nullable()
    val amountFils = long("amount_fils")
    val live = bool("live").default(true)
    val byId = uuid("by_id")
    val at = moment("at")
    override val primaryKey = PrimaryKey(id)
}

object ActivityTable : Table("activity") {
    val id = uuid("id").databaseGenerated()
    val worldId = uuid("world_id")
    val kind = code<ActivityKind>("kind")
    val at = moment("at")
    val byId = uuid("by_id").nullable()

    /** The person whose things it is about, for the feed of that person. */
    val ownerId = uuid("owner_id").nullable()
    val about = text("about")
    val linkKind = code<LinkKind>("link_kind").nullable()
    val linkId = text("link_id").nullable()
    val amountFils = long("amount_fils").nullable()
    override val primaryKey = PrimaryKey(id)
}

enum class JobState { waiting, running, failed }

object JobTable : Table("job") {
    val id = long("id").databaseGenerated()
    val kind = text("kind")
    val payload = jsonb<JsonObject>("payload", StoredJson)
    val state = code<JobState>("state").default(JobState.waiting)
    val runAt = moment("run_at")
    val attempts = integer("attempts").default(0)
    val maxAttempts = integer("max_attempts").default(3)
    val leaseUntil = moment("lease_until").nullable()
    val dedupeKey = text("dedupe_key").nullable()
    val lastError = text("last_error").nullable()
    val createdAt = moment("created_at")
    override val primaryKey = PrimaryKey(id)
}

enum class NumberKind { claim, payment }

object NumberCounterTable : Table("number_counter") {
    val kind = code<NumberKind>("kind")
    val year = integer("year")
    val last = integer("last")
    override val primaryKey = PrimaryKey(kind, year)
}

object DemoStateTable : Table("demo_state") {
    val id = integer("id").default(1)
    val story = integer("story")
    val seed = long("seed")
    val firstDay = date("first_day")
    val finishedAt = moment("finished_at").nullable()
    val livedUntil = moment("lived_until")
    override val primaryKey = PrimaryKey(id)
}

/** View: the sums and findings of a claim. */
object ClaimSumView : Table("claim_sum") {
    val claimId = uuid("claim_id")
    val lines = integer("lines")
    val totalFils = long("total_fils")
    val payableFils = long("payable_fils")
    val stops = integer("stops")
    val warns = integer("warns")
    val informs = integer("informs")
}

enum class SpendSource { expense, card }

enum class SpendStage { committed, spent }

/** View: what budgets, home and forecast count. Nobody adds up spending in another way. */
object SpendView : Table("spend") {
    /** The id of the expense or of the card payment, see [origin]. */
    val id = uuid("id")
    val origin = code<SpendSource>("source")
    val worldId = uuid("world_id")
    val personId = uuid("person_id")
    val departmentId = uuid("department_id")
    val categoryId = uuid("category_id").nullable()
    val day = date("day")
    val amountFils = long("amount_fils")
    val stage = code<SpendStage>("stage")

    /** The first day of the month. */
    val month = date("month")

    /** When the company came to know of it: the day of handing in, or the day the bank reported the payment. */
    val knownOn = date("known_on")
}

/** View: what a person still owes for a private payment with the company's card. */
object RepaymentOpenView : Table("repayment_open") {
    val repaymentId = uuid("repayment_id")
    val personId = uuid("person_id")
    val worldId = uuid("world_id")
    val amountFils = long("amount_fils")
    val openFils = long("open_fils")
}
