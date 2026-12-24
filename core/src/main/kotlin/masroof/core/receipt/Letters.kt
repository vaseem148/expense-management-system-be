package masroof.core.receipt

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.min

/** What different ways of writing the same thing have in common. */
internal object Letters {
    /** Marks that only say in which direction to write, and the line that makes an Arabic word longer. */
    private val unseen = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\u0640\\uFEFF]")
    private val accents = Regex("\\p{Mn}+")
    private val notInAWord = Regex("[^\\p{L}\\p{N}%]+")

    /** Latin digits, and letters instead of their printed forms (a PDF often has those). Otherwise as it stands on the paper. */
    fun plain(text: String): String =
        Normalizer
            .normalize(text, Normalizer.Form.NFKC)
            .replace(unseen, "")
            .map { letter ->
                when (letter) {
                    in '٠'..'٩' -> '0' + (letter - '٠')
                    in '۰'..'۹' -> '0' + (letter - '۰')
                    '٫' -> '.'
                    '٬', '،' -> ','
                    '−', '–', '—' -> '-'
                    '×' -> 'x'
                    else -> letter
                }
            }.joinToString("")
            .trim()

    /** Lower case, no accents, one spelling for each Arabic letter, cut into words. */
    fun words(text: String): List<String> =
        Normalizer
            .normalize(plain(text), Normalizer.Form.NFKD)
            .replace(accents, "")
            .lowercase()
            .map { letter ->
                when (letter) {
                    'ى', 'ی' -> 'ي'
                    'ة' -> 'ه'
                    'ک' -> 'ك'
                    'ٱ' -> 'ا'
                    else -> letter
                }
            }.joinToString("")
            .split(notInAWord)
            .filter(String::isNotEmpty)

    /**
     * The same word, although the recogniser took one letter for another. Short words are too close to each other: there only letters of
     * the same shape count.
     */
    fun alike(
        read: String,
        expected: String,
    ): Boolean {
        if (read == expected) return true
        val readShapes = read.map(::sameShape).joinToString("")
        val expectedShapes = expected.map(::sameShape).joinToString("")
        if (expected.length < SHORTEST) return expected.length > 2 && readShapes == expectedShapes
        if (abs(read.length - expected.length) > 1) return false
        return distance(readShapes, expectedShapes) <= if (expected.length >= LONG) 2 else 1
    }

    /** Digits and letters that look the same on bad paper. */
    private fun sameShape(letter: Char): Char =
        when (letter) {
            '0' -> 'o'
            '1', 'i', '|' -> 'l'
            '5' -> 's'
            '8' -> 'b'
            else -> letter
        }

    /** How many letters have to be changed, added or taken away (Levenshtein). */
    fun distance(
        a: String,
        b: String,
    ): Int {
        var above = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            row[0] = i
            for (j in 1..b.length) {
                row[j] = min(min(above[j], row[j - 1]) + 1, above[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            above = row
        }
        return above[b.length]
    }

    /** 1 for the same text, 0 for nothing in common. */
    fun likeness(
        a: String,
        b: String,
    ): Double {
        val longest = maxOf(a.length, b.length)
        return if (longest == 0) 1.0 else 1.0 - distance(a, b).toDouble() / longest
    }

    private const val SHORTEST = 5
    private const val LONG = 10
}
