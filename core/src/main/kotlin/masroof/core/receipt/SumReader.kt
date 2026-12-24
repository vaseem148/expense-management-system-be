package masroof.core.receipt

import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.mulDiv
import kotlin.math.abs

/** The money of a receipt. */
internal data class Sums(
    val total: Found<Money>?,
    val vat: Found<Money>?,
    val paidInCash: Boolean?,
)

/**
 * Finds the total among all the numbers of a receipt: not the sum before VAT, not what was handed over, not the change. Two things speak for
 * a number, what is written beside it and whether the others add up to it. A recogniser that takes an 8 for a 6 gets the words right, but
 * then the sums do not fit any more; so only a total that something else confirms is sure.
 */
internal class SumReader(
    private val rows: List<Row>,
    private val currency: ReceiptCurrency,
) {
    private class Sum(
        val amount: PrintedAmount,
        val row: Int,
        val kind: RowKind,
        val clear: Boolean,
    ) {
        val value get() = amount.value
    }

    private val sums: List<Sum> = findSums()
    private val values: Set<Long> = sums.map(Sum::value).toSet()

    private fun of(vararg kinds: RowKind) = sums.filter { it.kind in kinds }

    /** Every amount with what its row is about. A label without an amount belongs to the amount that stands alone in the next row. */
    private fun findSums(): List<Sum> {
        val found = mutableListOf<Sum>()
        var waiting: Pair<RowKind, Boolean>? = null
        rows.forEachIndexed { index, row ->
            val amounts = PrintedAmounts.of(row, currency.value.decimals)
            var kind = Labels.kindOf(row)
            var clear = kind == RowKind.TOTAL && Labels.isClearTotal(row)
            val alone = row.english.none { word -> word.any(Char::isLetter) && PrintedAmounts.currencyOf(word) == null }
            if (kind == RowKind.NONE && alone && waiting != null) {
                kind = waiting.first
                clear = waiting.second
            }
            waiting = if (amounts.isEmpty() && kind != RowKind.NONE) kind to clear else null
            amounts.forEach { found += Sum(it, index, kind, clear) }
        }
        return found
    }

    fun read(): Sums {
        val total = total()
        return Sums(
            total = total?.let { (sum, confidence) -> Found.of(Money(sum, currency.value), confidence) },
            vat = vat(total?.first),
            paidInCash = paidInCash(total?.first),
        )
    }

    private class Candidate(
        val value: Long,
        val confidence: Int,
    )

    private fun total(): Pair<Long, Int>? {
        val possible =
            sums.filter {
                it.value > 0 && it.kind != RowKind.CHANGE && it.kind != RowKind.COUNT &&
                    it.kind != RowKind.VAT
            }
        val labelled = of(RowKind.TOTAL).filter { it.value > 0 }
        // Numbers without decimals are tables, quantities and streets, unless a label or a currency says that they are money.
        val candidates =
            possible
                .filter { !it.amount.whole || it.kind == RowKind.TOTAL || it.amount.currency != null }
                .groupBy(Sum::value)
                .map { (value, places) -> Candidate(value, score(value, places, labelled)) }
                .sortedByDescending(Candidate::confidence)
        val best = candidates.firstOrNull() ?: return null
        val rival = candidates.getOrNull(1)
        val doubt = if (rival != null && best.confidence - rival.confidence < CLOSE) CLOSE else 0
        return (best.value to (best.confidence - doubt)).takeIf { best.confidence >= LEAST }
    }

    private fun score(
        value: Long,
        places: List<Sum>,
        labelled: List<Sum>,
    ): Int {
        var score =
            places.maxOf {
                when (it.kind) {
                    RowKind.TOTAL -> if (it.clear) 60 else 54
                    RowKind.CARD -> 34
                    RowKind.NET -> 20
                    RowKind.TENDERED -> 16
                    RowKind.CHARGE -> 0
                    else -> 14
                }
            }
        if (value == values.max() || value == labelled.maxOfOrNull(Sum::value)) score += 8
        score +=
            when {
                isNetAndVat(value) -> 32
                addsUp(value) -> 26
                hasVatInside(value) -> 24
                else -> 0
            }
        if (isPaid(value, places)) score += 16
        if (linesAddUp(value, places)) score += 16
        // The digits themselves: the best of the places at which this number stands.
        score -= doubt(places.maxOf { it.amount.confidence }, proven = isNetAndVat(value))
        if (currency.assumed) score -= 12
        // Another total that is larger, and that nothing here explains.
        if (labelled.any { it.value > value && it.clear } && places.none { it.clear }) score -= 20
        return score
    }

    /**
     * What a recogniser that is not certain about the digits costs. When net, VAT and total fit each other to the last fils, its doubts count
     * little: a digit that was misread would not fit.
     */
    private fun doubt(
        digits: Int,
        proven: Boolean,
    ): Int = ((GOOD_DIGITS - digits).coerceAtLeast(0) / 2).coerceAtMost(if (proven) SMALL_DOUBT else GOOD_DIGITS)

    /** The VAT that a sum with VAT contains. */
    private fun vatIn(total: Long): Long = mulDiv(total, RATE, 100 + RATE)

    private fun vatFor(total: Long): Sum? = of(RowKind.VAT).firstOrNull { abs(it.value - vatIn(total)) <= 1 && it.value > 0 }

    /** Somewhere stands the VAT of this total, and somewhere the rest of it. */
    private fun isNetAndVat(total: Long): Boolean {
        val vat = (vatFor(total)?.value ?: values.firstOrNull { it > MEANINGFUL && abs(it - vatIn(total)) <= 1 }) ?: return false
        return (total - vat) in values
    }

    /** VAT is 5 % of it, but the sum without VAT is not printed. */
    private fun hasVatInside(total: Long): Boolean = vatFor(total) != null

    /** The sum before VAT, the VAT and what else was charged make this total, whatever the rate. */
    private fun addsUp(total: Long): Boolean {
        val vat = of(RowKind.VAT).map(Sum::value).distinct().ifEmpty { listOf(0L) }
        val charges = of(RowKind.CHARGE).sumOf(Sum::value)
        return of(RowKind.NET).any { net ->
            net.value != total && vat.any { net.value + it == total || net.value + it + charges == total }
        }
    }

    /** The same sum was paid by card, or in cash with the right change. */
    private fun isPaid(
        total: Long,
        places: List<Sum>,
    ): Boolean {
        if (of(RowKind.CARD).any { it.value == total } && places.any { it.kind != RowKind.CARD }) return true
        val given = of(RowKind.TENDERED).map(Sum::value)
        val exactly = given.any { it == total } && places.any { it.kind == RowKind.TOTAL }
        return exactly || of(RowKind.CHANGE).any { change -> change.value > 0 && given.any { it - change.value == total } }
    }

    private fun linesAddUp(
        total: Long,
        places: List<Sum>,
    ): Boolean {
        val first = places.minOf(Sum::row)
        val lines =
            sums
                .filter { it.kind == RowKind.NONE && it.row < first && !it.amount.whole }
                .groupBy(Sum::row)
                .map { (_, row) -> row.last().value }
        if (lines.isEmpty() || (lines.size == 1 && lines.single() != total)) return false
        val sum = lines.sum()
        return sum == total || sum + of(RowKind.CHARGE).sumOf(Sum::value) == total
    }

    private fun vat(total: Long?): Found<Money>? {
        val labelled = of(RowKind.VAT)
        if (labelled.isEmpty()) return null
        val fitting = total?.let(::vatFor)
        if (fitting != null) return found(fitting, 92, proven = total - fitting.value in values)
        // It does not fit: then the paper is wrong (the sums add up all the same) or the reading is.
        val best = labelled.filter { !it.amount.whole || it.value == 0L }.maxByOrNull { it.amount.confidence } ?: return null
        val addsUp = total != null && of(RowKind.NET).any { it.value + best.value == total }
        return found(best, if (addsUp) 88 else 55, proven = false)
    }

    private fun found(
        sum: Sum,
        confidence: Int,
        proven: Boolean,
    ) = Found.of(Money(sum.value, currency.value), confidence - doubt(sum.amount.confidence, proven))

    private fun paidInCash(total: Long?): Boolean? {
        val cash = rows.any { row -> Labels.paysCash(row) } || of(RowKind.CHANGE).any { it.value > 0 }
        val card = rows.any { row -> Labels.paysByCard(row) }
        if (cash && card) {
            // Both words are there: what was paid with which decides.
            val byCard = of(RowKind.CARD).any { it.value == total }
            val inCash = of(RowKind.TENDERED).any { total != null && it.value >= total }
            return if (byCard == inCash) null else inCash
        }
        return if (cash) {
            true
        } else if (card) {
            false
        } else {
            null
        }
    }

    private companion object {
        const val RATE = 5L
        const val LEAST = 25

        /** Two candidates that are nearly equal: a coin decides, so nothing is sure. */
        const val CLOSE = 12

        /** Below this the recogniser itself has doubts about the digits. */
        const val GOOD_DIGITS = 88
        const val SMALL_DOUBT = 10

        /** VAT of a few fils fits too many numbers. */
        const val MEANINGFUL = 20L
    }
}

/** The currency of a receipt. [assumed]: nothing on the paper says it. */
internal data class ReceiptCurrency(
    val value: Currency,
    val assumed: Boolean,
) {
    companion object {
        private val emirates =
            setOf(
                "dubai",
                "sharjah",
                "ajman",
                "uae",
                "dhabi",
                "khaimah",
                "fujairah",
                "دبي",
                "الامارات",
                "ظبي",
                "الشارقه",
                "عجمان",
            )

        fun of(rows: List<Row>): ReceiptCurrency {
            val votes = mutableMapOf<Currency, Int>()
            for (row in rows) {
                val weight = if (Labels.kindOf(row) == RowKind.TOTAL) 5 else 1
                // In a PDF "GRAND TOTAL (USD)" is one piece.
                for (word in row.words.flatMap { piece -> piece.text.split(" ").map { piece.copy(text = it) } }) {
                    val own = PrintedAmounts.currencyOf(word.text)
                    val attached =
                        if (own ==
                            null
                        ) {
                            PrintedAmounts.of(Row(listOf(word)), 2).firstNotNullOfOrNull { it.currency }
                        } else {
                            null
                        }
                    (own ?: attached)?.let { votes.merge(it, weight, Int::plus) }
                }
            }
            votes.maxByOrNull { it.value }?.let { return ReceiptCurrency(it.key, assumed = false) }
            // A shop here does not always print the currency; its own address or its TRN says it just as well. The customer is always here.
            val shop = rows.takeWhile { !Labels.saysCustomer(it) }
            val here = shop.any { row -> row.english.any { it in emirates } || "+971" in row.text || Labels.saysTrn(row) }
            return ReceiptCurrency(Currency.AED, assumed = !here)
        }
    }
}
