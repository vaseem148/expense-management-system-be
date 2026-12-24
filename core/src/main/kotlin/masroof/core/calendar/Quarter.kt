package masroof.core.calendar

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus

/** A quarter of a calendar year, written "2026-Q4": the period of a VAT return of this company. */
data class Quarter(
    val year: Int,
    val number: Int,
) : Comparable<Quarter> {
    init {
        require(number in 1..4) { "a year has four quarters" }
    }

    val startsOn: LocalDate get() = LocalDate(year, (number - 1) * 3 + 1, 1)
    val endsOn: LocalDate get() = startsOn.plus(3, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)

    operator fun contains(day: LocalDate): Boolean = day in startsOn..endsOn

    fun previous(): Quarter = of(startsOn.minus(1, DateTimeUnit.DAY))

    fun next(): Quarter = of(endsOn.plus(1, DateTimeUnit.DAY))

    override fun compareTo(other: Quarter): Int = compareValuesBy(this, other, Quarter::year, Quarter::number)

    override fun toString(): String = "$year-Q$number"

    companion object {
        private val form = Regex("(20\\d\\d)-Q([1-4])")

        fun of(day: LocalDate): Quarter = Quarter(day.year, (day.month.number - 1) / 3 + 1)

        /** Null when it is not written like "2026-Q4". */
        fun parse(text: String): Quarter? =
            form.matchEntire(text)?.destructured?.let { (year, number) -> Quarter(year.toInt(), number.toInt()) }
    }
}
