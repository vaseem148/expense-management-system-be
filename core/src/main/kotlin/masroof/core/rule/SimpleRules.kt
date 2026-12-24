package masroof.core.rule

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import masroof.core.calendar.Holidays
import masroof.core.calendar.isWeekend
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.money.Money
import kotlin.uuid.Uuid

// The rules that need nothing but the expense itself.

/**
 * What is missing in the form. This is no rule that somebody could switch off: without a shop, a category and a purpose nobody can decide, and
 * the tax authority wants to know who was at a meal with clients.
 */
internal fun incomplete(expense: ExpenseFacts): Finding? {
    val withClients = expense.category?.code == CategoryCode.client_meal
    val missing =
        listOfNotNull(
            MissingField.merchant.takeIf { expense.merchant.isBlank() },
            MissingField.category.takeIf { expense.category == null },
            MissingField.purpose.takeIf { expense.purpose.isBlank() },
            MissingField.attendees.takeIf { withClients && expense.attendees.isBlank() },
            // nobody meets a client alone
            MissingField.units.takeIf { withClients && expense.units < 2 },
        )
    return if (missing.isEmpty()) null else Finding(FindingCode.incomplete, Severity.stop, FindingDetails(fields = missing))
}

/** Above this amount a receipt is needed; at exactly this amount it is not. */
internal fun receiptMissing(
    expense: ExpenseFacts,
    above: Money,
): FindingDetails? =
    if (expense.receipt == null && expense.amountAed > above) FindingDetails(amount = expense.amountAed, limit = above) else null

internal fun categoryBlocked(
    expense: ExpenseFacts,
    blocked: List<Uuid>,
): FindingDetails? =
    expense.category
        ?.id
        ?.takeIf { it in blocked }
        ?.let { FindingDetails(categoryId = it) }

/** Spent on a weekend or a public holiday. Some categories are fine on such days: a hotel does not close on Sunday. */
internal fun closedDay(
    expense: ExpenseFacts,
    settings: RuleSettings,
    holidays: Holidays,
): FindingDetails? {
    if (expense.category?.id in settings.categoryIds!!) return null
    val day = expense.spentOn
    val holiday = if (settings.holidays!!) holidays.on(day) else null
    return when {
        holiday != null -> FindingDetails(day = day, holiday = holiday.name)
        settings.weekend!! && day.isWeekend -> FindingDetails(day = day, weekday = day.dayOfWeek.isoDayNumber)
        else -> null
    }
}

/** Handed in later than `maxDays` after the day on the receipt; on the last of these days it is still fine. */
internal fun tooOld(
    expense: ExpenseFacts,
    asOf: LocalDate,
    maxDays: Int,
): FindingDetails? {
    val age = expense.spentOn.daysUntil(asOf)
    return if (age > maxDays) FindingDetails(day = expense.spentOn, days = age, maxDays = maxDays) else null
}
