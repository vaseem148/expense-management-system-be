package masroof.core.match

import masroof.core.expense.MerchantName
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * How alike two names of a shop are, 0 to 100. Banks write names in their own way: in capitals, with the payment service in front and the
 * place behind, cut off after some twenty letters, and with short forms: "MARINA GRID HTL DXB" is the Marina Grid Hotel.
 */
object NameLikeness {
    /** From here on it is the same name. */
    const val SAME = 95

    /** From here on it is worth calling similar. */
    const val SIMILAR = 70

    fun of(
        one: String,
        two: String,
    ): Int {
        val first = MerchantName.key(one)
        val second = MerchantName.key(two)
        if (first.isEmpty() || second.isEmpty()) return 0
        if (first == second) return 100
        return max(asOneWord(first, second), wordByWord(first.split(' '), second.split(' ')))
    }

    /** "CLOUDNEST" is "Cloud Nest", and "SAFFRON TABLE RESTAU" was cut off. */
    private fun asOneWord(
        first: String,
        second: String,
    ): Int {
        val short = minOf(first, second, compareBy(String::length)).replace(" ", "")
        val long = maxOf(first, second, compareBy(String::length)).replace(" ", "")
        return when {
            short == long -> 98
            short.length >= 12 && long.startsWith(short) -> 95
            short.length >= 8 && long.startsWith(short) -> 88
            else -> 0
        }
    }

    /**
     * Each word of the shorter name looks for its best partner. Words that many shops have ("restaurant", "station") count less than those
     * that make a name. When everything in the shorter name has a partner, the rest of the longer one is only an addition.
     */
    private fun wordByWord(
        first: List<String>,
        second: List<String>,
    ): Int {
        val (short, long) = if (first.size <= second.size) first to second else second to first
        val free = long.toMutableList()
        var matched = 0.0
        var fullyMatched = 0
        for (word in short.sortedByDescending(String::length)) {
            val (partner, likeness) = free.map { it to wordLikeness(word, it) }.maxByOrNull { it.second } ?: break
            if (likeness < WORD_FITS) continue
            free.remove(partner)
            matched += likeness * (weight(word) + weight(partner))
            fullyMatched++
        }
        val shared = matched / (first.sumOf(::weight) + second.sumOf(::weight))
        val whole = fullyMatched == short.size && short.any { weight(it) == 1.0 && it.length >= 4 }
        val inside = if (whole) 0.9 * matched / (2 * short.sumOf(::weight)).coerceAtLeast(matched) else 0.0
        return (max(shared, inside) * 100).roundToInt().coerceIn(0, 100)
    }

    private fun wordLikeness(
        one: String,
        two: String,
    ): Double {
        val short = if (one.length <= two.length) one else two
        val long = if (one.length <= two.length) two else one
        return when {
            one == two -> 1.0
            short.length >= 3 && long.startsWith(short) -> 0.95
            isShortForm(short, long) -> 0.9
            else -> (1.0 - editDistance(one, two).toDouble() / long.length).takeIf { it >= WORD_FITS && short.length >= 4 } ?: 0.0
        }
    }

    /** The same first letter and then letters of the word in their order, mostly its consonants: htl, mktp, intl, svcs. */
    private fun isShortForm(
        short: String,
        long: String,
    ): Boolean {
        if (short.length < 3 || short.length >= long.length || short[0] != long[0]) return false
        if (short.drop(1).any { it in VOWELS }) return false
        var at = 0
        for (letter in short) {
            at = long.indexOf(letter, at) + 1
            if (at == 0) return false
        }
        return true
    }

    /** Letters to insert, leave out, exchange or swap with the neighbour. */
    private fun editDistance(
        one: String,
        two: String,
    ): Int {
        val table = Array(one.length + 1) { row -> IntArray(two.length + 1) { column -> if (row == 0) column else row } }
        for (i in 1..one.length) {
            for (j in 1..two.length) {
                val exchange = if (one[i - 1] == two[j - 1]) 0 else 1
                var best = minOf(table[i - 1][j] + 1, table[i][j - 1] + 1, table[i - 1][j - 1] + exchange)
                val swapped = i > 1 && j > 1 && one[i - 1] == two[j - 2] && one[i - 2] == two[j - 1]
                if (swapped) best = min(best, table[i - 2][j - 2] + 1)
                table[i][j] = best
            }
        }
        return table[one.length][two.length]
    }

    private fun weight(word: String): Double {
        val common = word in COMMON || COMMON.any { isShortForm(word, it) }
        return if (common) 0.5 else 1.0
    }

    private const val WORD_FITS = 0.75
    private const val VOWELS = "aeiou"

    /** Words that say what a shop is, not which one. */
    private val COMMON =
        setOf(
            "restaurant",
            "cafe",
            "coffee",
            "grill",
            "kitchen",
            "bakery",
            "hotel",
            "suites",
            "resort",
            "taxi",
            "cab",
            "limo",
            "airlines",
            "airways",
            "airline",
            "station",
            "fuel",
            "petrol",
            "parking",
            "store",
            "stores",
            "shop",
            "market",
            "supermarket",
            "minimart",
            "hypermarket",
            "trading",
            "general",
            "electronics",
            "stationery",
            "services",
            "service",
            "group",
            "center",
            "centre",
            "mall",
            "hosting",
            "software",
            "online",
            "international",
            "business",
            "travel",
            "house",
            "pharmacy",
            "office",
        )
}
