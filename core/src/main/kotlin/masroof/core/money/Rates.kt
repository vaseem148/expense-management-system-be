package masroof.core.money

import kotlinx.datetime.LocalDate

/** Dirhams for one whole unit of a currency, times 1,000,000, and the day on which this rate was published. */
data class Rate(
    val micro: Long,
    val day: LocalDate,
) {
    init {
        require(micro > 0) { "a rate is more than zero" }
    }

    /** In dirhams, rounded half up once, at the end. */
    fun toAed(money: Money): Money = Money.aed(mulDiv(money.amount, micro * Currency.AED.perUnit, money.currency.perUnit * MICRO))

    companion object {
        const val MICRO = 1_000_000L

        /** A dirham is a dirham, on every day. */
        fun dirham(day: LocalDate): Rate = Rate(MICRO, day)
    }
}

/** The published rates. They come in from outside: the engine does not know where they are kept. */
fun interface Rates {
    /** The rate of this day, or of the last day before it that has one (a weekend, a holiday). Null when there is none at all. */
    fun on(
        day: LocalDate,
        currency: Currency,
    ): Rate?
}

/** Rates from a list, for the program and for tests. */
class RateTable(
    rates: Map<Currency, List<Rate>>,
) : Rates {
    private val byCurrency = rates.mapValues { (_, list) -> list.sortedBy(Rate::day) }

    override fun on(
        day: LocalDate,
        currency: Currency,
    ): Rate? = if (currency == Currency.AED) Rate.dirham(day) else byCurrency[currency]?.lastOrNull { it.day <= day }
}
