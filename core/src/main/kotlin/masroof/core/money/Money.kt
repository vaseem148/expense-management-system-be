package masroof.core.money

import kotlinx.serialization.Serializable

/**
 * An amount as a whole number of the smallest unit with its currency: 46200 AED is 462 dirhams. There is no floating number anywhere:
 * 0.1 + 0.2 is not 0.3 in a computer, and money has to add up.
 *
 * Two currencies never meet in one sum: that is a mistake of the program and stops it.
 */
@Serializable
data class Money(
    val amount: Long,
    val currency: Currency,
) : Comparable<Money> {
    operator fun plus(other: Money): Money = Money(Math.addExact(amount, same(other).amount), currency)

    operator fun minus(other: Money): Money = Money(Math.subtractExact(amount, same(other).amount), currency)

    operator fun times(factor: Long): Money = Money(Math.multiplyExact(amount, factor), currency)

    operator fun unaryMinus(): Money = Money(Math.negateExact(amount), currency)

    override fun compareTo(other: Money): Int = amount.compareTo(same(other).amount)

    val isZero: Boolean get() = amount == 0L

    /** This amount times a fraction, rounded half up once, at the end. */
    fun share(
        numerator: Long,
        denominator: Long,
    ): Money = Money(mulDiv(amount, numerator, denominator), currency)

    /**
     * Cuts the amount into parts in the ratio of the weights. The parts always add up to the whole again: what rounding leaves over goes,
     * one smallest unit each, to the parts that lost most of it.
     */
    fun split(weights: List<Long>): List<Money> {
        require(
            weights.isNotEmpty() && weights.all { it >= 0 } && weights.any { it > 0 },
        ) { "weights are not negative and not all zero" }
        val sum = weights.fold(0L, Math::addExact)
        val sign = if (amount < 0) -1 else 1
        val whole = Math.absExact(amount).toBigInteger()
        val parts = weights.map { (whole * it.toBigInteger()).divideAndRemainder(sum.toBigInteger()) }
        val floors = parts.map { it[0].toLong() }.toLongArray()
        val left = Math.absExact(amount) - floors.sum()
        parts.indices
            .sortedWith(compareByDescending<Int> { parts[it][1] }.thenBy { it })
            .take(left.toInt())
            .forEach { floors[it]++ }
        return floors.map { Money(it * sign, currency) }
    }

    private fun same(other: Money): Money {
        require(other.currency == currency) { "$currency and ${other.currency} cannot be added or compared" }
        return other
    }

    override fun toString(): String {
        val digits = Math.absExact(amount).toString().padStart(currency.decimals + 1, '0')
        val whole = digits.dropLast(currency.decimals)
        val rest = digits.takeLast(currency.decimals)
        return "$currency ${if (amount < 0) "-" else ""}$whole${if (rest.isEmpty()) "" else ".$rest"}"
    }

    companion object {
        fun aed(fils: Long): Money = Money(fils, Currency.AED)

        fun zero(currency: Currency = Currency.AED): Money = Money(0, currency)
    }
}

/** Adds up amounts of one currency; nothing at all is zero dirhams, or zero of the currency that is given. */
fun Iterable<Money>.sum(currency: Currency = Currency.AED): Money = fold(Money.zero(currency), Money::plus)

/** a * b / c, rounded half up (away from zero for a tie), exact also where a * b does not fit into 64 bits. */
fun mulDiv(
    a: Long,
    b: Long,
    c: Long,
): Long {
    require(c > 0) { "the divisor is more than zero" }
    val product = a.toBigInteger() * b.toBigInteger()
    val (quotient, rest) = product.abs().divideAndRemainder(c.toBigInteger())
    val up = if (rest.shiftLeft(1) >= c.toBigInteger()) quotient + java.math.BigInteger.ONE else quotient
    return (if (product.signum() < 0) up.negate() else up).longValueExact()
}
