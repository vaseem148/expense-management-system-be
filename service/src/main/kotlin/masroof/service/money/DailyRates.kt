package masroof.service.money

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import masroof.core.money.Currency
import masroof.core.money.Rate
import masroof.core.money.Rates
import masroof.core.money.mulDiv

/**
 * What a foreign currency costs in dirhams on a day. **These rates are made up**, and the README says so: a demo must not depend on a bank
 * that answers, and a table of real rates could not be published with it. They are a pure function of the day, so a dollar spent on
 * 3 March costs the same on every computer and after every start.
 *
 * What is fixed in the real world is fixed here as well: the dirham hangs on the US dollar (3.6725), and so do the riyals of Saudi Arabia
 * and Qatar, the dinar of Bahrain and the rial of Oman. The others drift around a level that is near the real one.
 *
 * Rates are published from Monday to Friday. On a Saturday and a Sunday the one of Friday counts, and `Rate.day` says so.
 */
object DailyRates : Rates {
    /** `micro`: dirhams for one unit, times 1,000,000. `swing`: how far it drifts from there, in millionths. */
    private data class Level(
        val micro: Long,
        val swing: Long,
    )

    private val levels =
        mapOf(
            Currency.USD to Level(3_672_500, 0),
            Currency.SAR to Level(979_333, 0),
            Currency.QAR to Level(1_008_929, 0),
            Currency.BHD to Level(9_767_287, 0),
            Currency.OMR to Level(9_551_365, 0),
            Currency.KWD to Level(11_960_000, 4_000),
            Currency.EUR to Level(4_290_000, 25_000),
            Currency.GBP to Level(4_940_000, 25_000),
            Currency.CHF to Level(4_610_000, 25_000),
            Currency.SGD to Level(2_850_000, 15_000),
            Currency.INR to Level(41_600, 15_000),
            Currency.JPY to Level(24_100, 35_000),
        )

    private val first = LocalDate(2015, 1, 1)

    /** A turning point every so many days; between two of them a rate moves in a straight line. */
    private const val STRETCH = 45

    override fun on(
        day: LocalDate,
        currency: Currency,
    ): Rate? {
        if (currency == Currency.AED) return Rate.dirham(day)
        if (day < first) return null
        val published = lastWeekday(day)
        val level = levels[currency] ?: return null
        return Rate(mulDiv(level.micro, MILLION + drift(currency, level.swing, published), MILLION), published)
    }

    private fun lastWeekday(day: LocalDate): LocalDate =
        day.minus((day.dayOfWeek.isoDayNumber - 5).coerceAtLeast(0), DateTimeUnit.DAY)

    private fun drift(
        currency: Currency,
        swing: Long,
        day: LocalDate,
    ): Long {
        if (swing == 0L) return 0
        val number = first.daysUntil(day)
        val stretch = Math.floorDiv(number, STRETCH)
        val along = Math.floorMod(number, STRETCH)
        val from = scatter("$currency turn $stretch", swing)
        val to = scatter("$currency turn ${stretch + 1}", swing)
        return (from * (STRETCH - along) + to * along) / STRETCH + scatter("$currency day $number", swing / 20)
    }

    /** The same words give the same number, somewhere from -reach to +reach (the mixing step of SplitMix64). */
    private fun scatter(
        words: String,
        reach: Long,
    ): Long {
        var bits = words.fold(1_125_899_906_842_597L) { sum, letter -> sum * 31 + letter.code }
        bits = (bits xor (bits ushr 30)) * -0x40a7b892e31b1a47L
        bits = (bits xor (bits ushr 27)) * -0x6b2fb644ecceee15L
        bits = bits xor (bits ushr 31)
        return Math.floorMod(bits, 2 * reach + 1) - reach
    }

    private const val MILLION = 1_000_000L
}
