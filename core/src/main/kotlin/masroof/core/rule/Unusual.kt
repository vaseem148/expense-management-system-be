package masroof.core.rule

import masroof.core.expense.ExpenseFacts
import masroof.core.money.Money
import masroof.core.money.mulDiv
import kotlin.math.max

/**
 * Far above what this person usually pays in this category; while the person has too few purchases to compare with, what the company pays.
 *
 * "Far" is the robust z-score of Iglewicz and Hoaglin: the distance from the median, measured in 1.4826 times the median absolute deviation.
 * `strictness` 35 is their 3.5. The measure has a floor, because somebody who always pays exactly AED 5.00 for a tea has no spread at all,
 * and a tea for AED 7.00 is nothing to talk about.
 *
 * Nights and people count: five nights are compared with five usual nights.
 */
internal fun unusualAmount(
    expense: ExpenseFacts,
    elsewhere: Elsewhere,
    strictness: Int,
    minCount: Int,
): FindingDetails? {
    val usual = elsewhere.usual[expense.category?.id ?: return null] ?: return null
    val (basis, spread) =
        listOf(FindingBasis.person to usual.person, FindingBasis.company to usual.company)
            .firstNotNullOfOrNull { (basis, spread) -> spread?.takeIf { it.count >= minCount }?.let { basis to it } }
            ?: return null
    val spreadOfOne = maxOf(mulDiv(spread.mad, 14_826, 10_000), mulDiv(spread.median, 15, 100), SMALLEST_SPREAD)
    if (Spread.perUnit(expense) <= spread.median + mulDiv(spreadOfOne, strictness.toLong(), 10)) return null
    val usualAmount = max(1, spread.median * max(1, expense.units))
    return FindingDetails(
        amount = expense.amountAed,
        usual = Money.aed(usualAmount),
        times = mulDiv(expense.amountAed.amount, 10, usualAmount).coerceAtMost(100_000).toInt(),
        count = spread.count,
        basis = basis,
    )
}

/** AED 10.00: differences of a few dirhams are never worth a word. */
private const val SMALLEST_SPREAD = 1_000L
