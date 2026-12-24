package masroof.core.budget

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeBetween
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.plusMonth
import masroof.core.money.Money.Companion.aed
import kotlin.math.exp
import kotlin.random.Random
import kotlin.random.asJavaRandom

class BudgetsTest :
    StringSpec({
        val december = YearMonth(2026, 12)

        /** The months before December 2026, the last one November: until the 14th always 100, afterwards what is given. */
        fun months(vararg rests: Long): List<SpendingMonth> {
            var month = YearMonth(2025, 12)
            val all = generateSequence(month) { it.plusMonth() }.takeWhile { it < december }.toList().takeLast(rests.size)
            return all.zip(rests.toList()) { which, rest ->
                SpendingMonth(
                    which,
                    List(14) { if (it == 0) 100L else 0L } + List(15) { 0L } + rest,
                )
            }
        }
        val today = LocalDate(2026, 12, 14)
        val soFar = SpendingMonth(december, listOf(0, 70))

        "the rest of the month is what the rest of past months was, on top of what is known today" {
            val forecast = Budgets.forecast(months(500, 500, 500, 500, 500, 500), soFar, today)!!
            forecast shouldBe Forecast(aed(570), aed(570), aed(570), chance = 80, tested = 1, inside = 1)
        }

        "the range comes from how far the past months lay apart" {
            val forecast = Budgets.forecast(months(100, 200, 300, 400, 500, 600, 700, 800, 900), soFar, today)!!
            forecast.low shouldBe aed(170)
            forecast.likely shouldBe aed(570)
            forecast.high shouldBe aed(970)
        }

        "the test of the past is counted: each month with only the months before it" {
            // five quiet months, then one that nobody could have foreseen, then quiet ones again
            val forecast = Budgets.forecast(months(500, 510, 490, 500, 505, 9_000, 500, 500), soFar, today)!!
            forecast.tested shouldBe 3
            forecast.inside shouldBe 2
        }

        "five months are too few, six are enough, and only months before this one count" {
            Budgets.forecast(months(1, 2, 3, 4, 5), soFar, today) shouldBe null
            (Budgets.forecast(months(1, 2, 3, 4, 5, 6), soFar, today) == null) shouldBe false
            val later = SpendingMonth(YearMonth(2027, 1), listOf(1))
            Budgets.forecast(months(1, 2, 3, 4, 5) + later, soFar, today) shouldBe null
            Budgets.forecast(months(1, 2, 3, 4, 5, 6), soFar, LocalDate(2027, 1, 1)) shouldBe null
        }

        "what comes in after a month is over belongs to it, and nobody knew it on the last day" {
            val late = months(0, 0, 0, 0, 0, 0).map { SpendingMonth(it.month, List(it.month.numberOfDays) { 10L } + 250L) }
            Budgets.forecast(late, soFar, LocalDate(2026, 12, 31))!!.likely shouldBe aed(70 + 250)
            // a month of 30 days has no 31st: what came in late is not taken for its last day
            late.first { it.month.numberOfDays == 30 }.knownOn(31) shouldBe 300
        }

        "the end is never below what is known already, also when past months had nothing" {
            val forecast = Budgets.forecast(months(0, 0, 0, 0, 0, 900), soFar, today)!!
            (forecast.low >= aed(70)) shouldBe true
            (forecast.low <= forecast.likely && forecast.likely <= forecast.high) shouldBe true
        }

        "eighty percent are eighty percent, also after few months: ten thousand worlds" {
            val random = Random(20_261_224)
            val bell = random.asJavaRandom()
            for (count in listOf(6, 8, 12)) {
                val inside =
                    (1..10_000).count {
                        val rests = LongArray(count + 1) { (exp(9 + 0.5 * bell.nextGaussian())).toLong() }
                        val forecast = Budgets.forecast(months(*rests.copyOf(count)), soFar, today)!!
                        aed(70 + rests.last()) in forecast.low..forecast.high
                    }
                withClue("$count months: $inside of 10000") { (inside / 10_000.0).shouldBeBetween(0.74, 0.85, 0.0) }
            }
        }

        "fine, tight, over" {
            fun forecast(
                likely: Long,
                high: Long,
            ) = Forecast(aed(0), aed(likely), aed(high), 80, 7, 6)
            Budgets.outlook(null, aed(5), aed(0), null) shouldBe Outlook.no_budget
            Budgets.outlook(aed(1_000), aed(600), aed(400), null) shouldBe Outlook.fine
            Budgets.outlook(aed(1_000), aed(600), aed(401), null) shouldBe Outlook.over
            Budgets.outlook(aed(1_000), aed(100), aed(0), forecast(900, 1_000)) shouldBe Outlook.fine
            Budgets.outlook(aed(1_000), aed(100), aed(0), forecast(900, 1_001)) shouldBe Outlook.tight
            Budgets.outlook(aed(1_000), aed(100), aed(0), forecast(1_001, 1_300)) shouldBe Outlook.over
        }

        "percent of the budget" {
            Budgets.usedPercent(aed(8_300_000), aed(6_245_290), aed(360_050)) shouldBe 80
            Budgets.usedPercent(aed(3), aed(2), aed(0)) shouldBe 67
            Budgets.usedPercent(null, aed(2), aed(0)) shouldBe null
            Budgets.usedPercent(aed(0), aed(2), aed(0)) shouldBe null
        }
    })
