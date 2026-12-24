package masroof.core.money

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.enum
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.list
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode

class MoneyTest :
    StringSpec({
        "money is written as in the contract" {
            Json.encodeToString(Money(46_200, Currency.AED)) shouldBe """{"amount":46200,"currency":"AED"}"""
        }

        "it adds within one currency and refuses two" {
            Money.aed(1050) + Money.aed(-50) shouldBe Money.aed(1000)
            shouldThrow<IllegalArgumentException> { Money.aed(1) + Money(1, Currency.USD) }
            shouldThrow<IllegalArgumentException> { Money.aed(1) > Money(1, Currency.USD) }
            emptyList<Money>().sum() shouldBe Money.aed(0)
            listOf(Money(5, Currency.KWD), Money(7, Currency.KWD)).sum(Currency.KWD) shouldBe Money(12, Currency.KWD)
        }

        "a sum that does not fit is an error, not a small number" {
            shouldThrow<ArithmeticException> { Money.aed(Long.MAX_VALUE) + Money.aed(1) }
        }

        "it is read with the decimals of its currency" {
            Money(46_205, Currency.AED).toString() shouldBe "AED 462.05"
            Money(12_345, Currency.KWD).toString() shouldBe "KWD 12.345"
            Money(1_500, Currency.JPY).toString() shouldBe "JPY 1500"
            Money(-5, Currency.AED).toString() shouldBe "AED -0.05"
        }

        "a half is rounded up, just below a half is not, and below zero it is the same the other way" {
            mulDiv(1, 1, 2) shouldBe 1
            mulDiv(3, 1, 2) shouldBe 2
            mulDiv(149, 1, 100) shouldBe 1
            mulDiv(150, 1, 100) shouldBe 2
            mulDiv(-150, 1, 100) shouldBe -2
            mulDiv(-149, 1, 100) shouldBe -1
        }

        "rounding is the one of the textbook, also where the product does not fit into 64 bits" {
            checkAll(
                Arb.long(-1_000_000_000_000, 1_000_000_000_000),
                Arb.long(0, 1_000_000_000_000),
                Arb.long(1, 1_000_000_000),
            ) { a, b, c ->
                val exact = BigDecimal(a).multiply(BigDecimal(b)).divide(BigDecimal(c), 0, RoundingMode.HALF_UP)
                if (exact.abs() < BigDecimal(Long.MAX_VALUE)) mulDiv(a, b, c) shouldBe exact.longValueExact()
            }
        }

        "parts add up to the whole again" {
            Money.aed(100).split(listOf(1, 1, 1)).map(Money::amount) shouldBe listOf(34, 33, 33)
            Money.aed(-100).split(listOf(1, 1, 1)).map(Money::amount) shouldBe listOf(-34, -33, -33)
            Money.aed(5).split(listOf(0, 3, 0)).map(Money::amount) shouldBe listOf(0, 5, 0)
            checkAll(
                Arb.long(-1_000_000_000_000, 1_000_000_000_000),
                Arb.list(Arb.long(0, 1_000_000_000), 1..12),
                Arb.enum<Currency>(),
            ) { amount, weights, currency ->
                if (weights.any { it > 0 }) {
                    val whole = Money(amount, currency)
                    val parts = whole.split(weights)
                    parts.sum(currency) shouldBe whole
                    val sum = weights.sum()
                    parts.zip(weights).all { (part, weight) ->
                        val fair =
                            BigDecimal(
                                amount,
                            ).multiply(BigDecimal(weight)).divide(BigDecimal(sum), 6, RoundingMode.HALF_UP)
                        (BigDecimal(part.amount) - fair).abs() <= BigDecimal.ONE
                    } shouldBe true
                }
            }
        }

        "nothing can be split over nobody" {
            shouldThrow<IllegalArgumentException> { Money.aed(100).split(emptyList()) }
            shouldThrow<IllegalArgumentException> { Money.aed(100).split(listOf(0, 0)) }
            shouldThrow<IllegalArgumentException> { Money.aed(100).split(listOf(2, -1)) }
        }

        "every currency has its decimals" {
            Currency.AED.perUnit shouldBe 100
            Currency.KWD.perUnit shouldBe 1000
            Currency.JPY.perUnit shouldBe 1
            Currency.of("USD") shouldBe Currency.USD
            Currency.of("usd") shouldBe null
            checkAll(Arb.enum<Currency>(), Arb.int(0, 5)) { currency, whole ->
                Money(whole * currency.perUnit, currency).toString().substringBefore('.') shouldBe "${currency.name} $whole"
            }
        }
    })
