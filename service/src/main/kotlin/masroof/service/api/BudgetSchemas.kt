package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.serialization.Serializable
import masroof.core.budget.Forecast
import masroof.core.budget.Outlook
import masroof.core.money.Money
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A department in a month, or the whole company when there is no department. */
@Serializable
data class Budget(
    val departmentId: Uuid?,
    val month: YearMonth,
    val budget: Money?,
    val spent: Money,
    val committed: Money,
    val left: Money?,
    val usedPercent: Int?,
    val outlook: Outlook,
    val forecast: Forecast?,
    val version: Int?,
)

@Serializable
data class BudgetList(
    val month: YearMonth,
    val items: List<Budget>,
    val total: Budget,
)

@Serializable
data class BudgetDay(
    val day: LocalDate,
    val spent: Money,
    val committed: Money,
)

@Serializable
data class BudgetMonth(
    val month: YearMonth,
    val spent: Money,
    val budget: Money?,
)

@Serializable
data class BudgetDetail(
    val budget: Budget,
    val days: List<BudgetDay>,
    val months: List<BudgetMonth>,
    val categories: List<CategoryTotal>,
)

/** Without a version there was no budget for this month yet. */
@Serializable
data class BudgetUpdate(
    val amount: MoneyInput,
    /** Also for the eleven months after it. */
    val andAfter: Boolean,
    val version: Int?,
)

enum class SpendingScope { mine, team, company }

@Serializable
data class DayTotal(
    val day: LocalDate,
    val total: Money,
)

@Serializable
data class CategorySpending(
    val categoryId: Uuid?,
    val total: Money,
    val count: Int,
)

@Serializable
data class MonthSummary(
    val month: YearMonth,
    val scope: SpendingScope,
    val total: Money,
    val previous: Money,
    val categories: List<CategorySpending>,
    val days: List<DayTotal>,
)

@Serializable
data class HomeMine(
    val loose: Tally,
    val drafts: Tally,
    val waiting: Tally,
    val sentBack: Tally,
    val payable: Tally,
    val paid: Tally,
    val cardsWithoutReceipt: Tally,
    val owed: Tally,
)

@Serializable
data class HomeApprovals(
    val waiting: Tally,
    val clean: Tally,
    val oldest: Instant?,
)

@Serializable
data class HomeFinance(
    val toPay: Tally,
    val openCards: Tally,
    val quarter: String,
    val vatReclaimed: Money,
    val vatMissing: Tally,
    val vatReview: Tally,
)

@Serializable
data class Home(
    val mine: HomeMine,
    val approvals: HomeApprovals?,
    val finance: HomeFinance?,
    val month: MonthSummary,
    val budget: Budget?,
    val activity: List<Activity>,
)
