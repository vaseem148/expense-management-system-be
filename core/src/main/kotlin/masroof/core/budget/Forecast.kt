package masroof.core.budget

import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.serialization.Serializable
import masroof.core.money.Money
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * What became known of the spending of one month, day by day, in fils: `perDay[0]` on the first day of the month, and so on. What comes in after
 * the month is over (a receipt that is handed in late) is one more entry after its last day. The sum is what the month has cost in the end.
 */
data class SpendingMonth(
    val month: YearMonth,
    val perDay: List<Long>,
) {
    val total: Long get() = perDay.sum()

    /** What was known on the evening of this day of the month; on the 31st of a short month what was known on its last day. */
    fun knownOn(dayOfMonth: Int): Long = perDay.take(minOf(dayOfMonth, month.numberOfDays)).sum()
}

/**
 * Where the month will end. The real end lies between `low` and `high` with a chance of about `chance` percent. `tested` past months were
 * predicted in the same way from the same day of the month, each only with the months before it; `inside` of them ended within their range.
 */
@Serializable
data class Forecast(
    val low: Money,
    val likely: Money,
    val high: Money,
    val chance: Int,
    val tested: Int,
    val inside: Int,
)

/**
 * `tight`: the high end of the forecast passes the budget. `over`: spent and committed do already, or the likely end does.
 */
enum class Outlook { fine, tight, over, no_budget }

object Budgets {
    /** Fewer months say nothing about a month. */
    const val MONTHS_NEEDED = 6

    /** How often the end shall lie within the range. */
    const val CHANCE = 80

    /**
     * `past`: the months before this one, whole, in any order; `current`: this month until `today`. Null when there are fewer than six
     * months of history, or when `today` is not in this month.
     *
     * The rest of the month is what the rest of past months was, from the same day on: what came after the 14th in October, in September ... No curve is
     * drawn from today's sum, because a flight on the second day does not mean fifteen flights. The range comes from how far these rests lay apart.
     */
    fun forecast(
        past: List<SpendingMonth>,
        current: SpendingMonth,
        today: LocalDate,
    ): Forecast? {
        if (today.year != current.month.year || today.month != current.month.month) return null
        val history = past.filter { it.month < current.month }.sortedBy(SpendingMonth::month)
        if (history.size < MONTHS_NEEDED) return null
        val day = today.day
        val range = range(history, current.knownOn(day), day)
        val tested =
            (MIN_BEFORE_TEST..<history.size).map { index ->
                val month = history[index]
                month.total in range(history.subList(0, index), month.knownOn(day), day)
            }
        return Forecast(
            low = Money.aed(range.low),
            likely = Money.aed(range.likely),
            high = Money.aed(range.high),
            chance = CHANCE,
            tested = tested.size,
            inside = tested.count { it },
        )
    }

    fun outlook(
        budget: Money?,
        spent: Money,
        committed: Money,
        forecast: Forecast?,
    ): Outlook =
        when {
            budget == null -> Outlook.no_budget
            spent + committed > budget || (forecast != null && forecast.likely > budget) -> Outlook.over
            forecast != null && forecast.high > budget -> Outlook.tight
            else -> Outlook.fine
        }

    /** Whole percent of the budget that is spent or committed, rounded half up; null without a budget. */
    fun usedPercent(
        budget: Money?,
        spent: Money,
        committed: Money,
    ): Int? =
        budget?.takeIf { it.amount > 0 }?.let {
            (spent + committed)
                .share(100, it.amount)
                .amount
                .coerceIn(0, 100_000)
                .toInt()
        }

    private class Range(
        val low: Long,
        val likely: Long,
        val high: Long,
    ) {
        operator fun contains(end: Long): Boolean = end in low..high
    }

    private fun range(
        history: List<SpendingMonth>,
        known: Long,
        day: Int,
    ): Range {
        val rests = history.map { max(0, it.total - it.knownOn(day)).toDouble() }.sorted()
        return Range(
            low = known + floor(quantile(rests, TAIL)).coerceAtLeast(0.0).toLong(),
            likely = known + quantile(rests, 0.5).roundToLong(),
            high = known + ceil(quantile(rests, 1 - TAIL)).toLong(),
        )
    }

    /**
     * The value below which this share of *future* months will be, from few past ones. The n values that were seen cut the line into n + 1 pieces, and
     * the next one falls into each of them equally often; so the smallest of nine is the 10 % point, not the 0 % point. Beyond the
     * smallest and the largest the line goes on with the slope that it had there. (The usual quantile of a sample would
     * promise 80 % and hold 70 %; a test simulates it.) `values` are sorted.
     */
    private fun quantile(
        values: List<Double>,
        share: Double,
    ): Double {
        val place = share * (values.size + 1) - 1
        val below = floor(place).toInt().coerceIn(0, values.size - 2)
        return values[below] + (values[below + 1] - values[below]) * (place - below)
    }

    /** What may lie outside at each end. */
    private const val TAIL = (100 - CHANCE) / 200.0

    /** A month is only tested when at least this many months before it are known. */
    private const val MIN_BEFORE_TEST = 5
}
