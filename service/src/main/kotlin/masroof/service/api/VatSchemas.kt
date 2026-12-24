package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import masroof.core.expense.Invoice
import masroof.core.money.Money
import kotlin.uuid.Uuid

@Serializable
data class QuarterSums(
    /** `2026-Q4`, see [masroof.core.calendar.Quarter]. */
    val quarter: String,
    val startsOn: LocalDate,
    val endsOn: LocalDate,
    val running: Boolean,
    val lines: Int,
    val reclaimed: Tally,
    val blocked: Tally,
    val evidenceMissing: Tally,
    val review: Tally,
)

@Serializable
data class QuarterList(
    val items: List<QuarterSums>,
)

@Serializable
data class VatLine(
    val expenseId: Uuid,
    val claimNumber: String,
    val owner: PersonRef,
    val supplier: String,
    val spentOn: LocalDate,
    val categoryId: Uuid,
    val invoice: Invoice,
    val net: Money,
    val vat: VatView,
    val receiptId: Uuid?,
    val demoShared: Boolean,
    val version: Int,
)

@Serializable
data class VatCategory(
    val categoryId: Uuid,
    val reclaimed: Money,
    val lost: Money,
)

@Serializable
data class VatReport(
    val sums: QuarterSums,
    val categories: List<VatCategory>,
    val items: List<VatLine>,
    val page: Int,
    val limit: Int,
    val total: Int,
)
