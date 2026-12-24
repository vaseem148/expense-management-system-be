package masroof.core.rule

import kotlinx.datetime.daysUntil
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Grade
import masroof.core.expense.MerchantName
import masroof.core.money.Money
import masroof.core.money.sum
import kotlin.math.abs
import kotlin.math.max

/** The limits that hold for this category and grade: those of the grade when it has any, else those for everybody. */
internal fun limitsFor(
    expense: ExpenseFacts,
    grade: Grade,
    limits: List<CategoryLimit>,
): List<CategoryLimit> {
    val ofCategory = limits.filter { it.categoryId == expense.category?.id }
    return ofCategory.filter { it.grade == grade }.ifEmpty { ofCategory.filter { it.grade == null } }
}

/** Above the limit of the category. When it passes two limits (per person and per day), the one that is passed by more is named. */
internal fun overLimit(
    expense: ExpenseFacts,
    scene: Scene,
    limits: List<CategoryLimit>,
): FindingDetails? =
    limitsFor(expense, scene.spender.grade, limits)
        .map { line ->
            val units = if (line.per == LimitPer.person || line.per == LimitPer.night) max(1, expense.units) else 1
            val amount = if (line.per == LimitPer.day) spentThatDay(expense, scene) else expense.amountAed
            val limit = line.limit * units.toLong()
            FindingDetails(
                amount = amount,
                limit = limit,
                over = amount - limit,
                limitEach = line.limit,
                units = units,
                per = line.per,
                grade = scene.spender.grade,
            )
        }.filter { it.over!!.amount > 0 }
        .maxByOrNull { it.over!!.amount }

/** What this person spent in this category on that day, up to and including this expense: the one that passes the limit gets the finding. */
private fun spentThatDay(
    expense: ExpenseFacts,
    scene: Scene,
): Money =
    expense.amountAed +
        scene.own
            .filter { it.spentOn == expense.spentOn && it.category?.id == expense.category?.id && scene.cameFirst(it, expense) }
            .map(ExpenseFacts::amountAed)
            .sum()

/**
 * One bill cut into parts that each stay under a limit: the same person at the same shop, within `days` days (2: the same day and the next),
 * and together above the limit for one purchase. A limit per person counts for one day only: two lunches are two lunches.
 *
 * It says nothing where several purchases in a row are normal. Two rides with the same taxi company on one day are two rides.
 */
internal fun splitPurchase(
    expense: ExpenseFacts,
    scene: Scene,
    days: Int,
    limits: List<CategoryLimit>,
): FindingDetails? {
    val shop = MerchantName.key(expense.merchant)
    if (shop.isEmpty() || expense.category == null || expense.category.code in boughtOneByOne) return null
    val before =
        scene.own.filter {
            it.category?.id == expense.category.id && MerchantName.key(it.merchant) == shop && scene.cameFirst(it, expense)
        }
    return limitsFor(expense, scene.spender.grade, limits).firstNotNullOfOrNull { line ->
        val reach =
            when (line.per) {
                LimitPer.expense -> days

                LimitPer.person -> 1

                // the day is added up already, and nights are paid one by one
                LimitPer.day, LimitPer.night -> return@firstNotNullOfOrNull null
            }
        val parts = heaviestWindow(expense, before, reach)
        val units = if (line.per == LimitPer.person) (parts + expense).maxOf { max(1, it.units) } else 1
        val limit = line.limit * units.toLong()
        val total = (parts + expense).map(ExpenseFacts::amountAed).sum()
        // an amount that is above the limit alone has its own finding
        if (parts.isEmpty() || total <= limit || (parts + expense).any { it.amountAed > limit }) return@firstNotNullOfOrNull null
        FindingDetails(
            count = parts.size + 1,
            total = total,
            limit = limit,
            days = (parts + expense).let { all -> all.minOf { it.spentOn }.daysUntil(all.maxOf { it.spentOn }) + 1 },
            others = parts.sortedBy(ExpenseFacts::spentOn).take(MOST_OTHERS).map(OtherExpense::of),
        )
    }
}

/** Of all stretches of `days` days that contain this expense, the other purchases of the one in which most was spent. */
private fun heaviestWindow(
    expense: ExpenseFacts,
    before: List<ExpenseFacts>,
    days: Int,
): List<ExpenseFacts> {
    val near = before.filter { abs(it.spentOn.daysUntil(expense.spentOn)) < days }
    return (near.map(ExpenseFacts::spentOn) + expense.spentOn)
        .distinct()
        .filter { it <= expense.spentOn }
        .map { first -> near.filter { first.daysUntil(it.spentOn) in 0..<days } }
        .maxByOrNull { window -> window.sumOf { it.amountAed.amount } }
        .orEmpty()
}

private const val MOST_OTHERS = 20

/** Several of these on one day are several purchases, not one that was cut into parts. */
private val boughtOneByOne =
    setOf(
        CategoryCode.taxi,
        CategoryCode.fuel_parking,
        CategoryCode.travel_meal,
        CategoryCode.hotel,
        CategoryCode.flight,
        CategoryCode.government_fee,
        CategoryCode.fine,
    )
