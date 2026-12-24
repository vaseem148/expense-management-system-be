package masroof.service.reading

import masroof.core.receipt.Word
import masroof.service.files.Grey
import kotlin.math.max
import kotlin.math.min

/** The words of a cleaned picture in both languages. English and all numbers are read first, Arabic only where something else stands. */
internal object ScannedWords {
    /** Below this the English reader looked at something that is no English. */
    private const val STRANGE = 62
    private const val GOOD = 86
    private const val DOUBTFUL = 40
    private const val NOISE = 15
    private const val QUARTER = 0.25
    private val amount = Regex("[0-9][0-9,]*[.,][0-9]{1,3}")

    fun of(
        scan: Grey,
        ocr: Ocr,
    ): List<Word> {
        val english = ocr.words(scan, Ocr.Language.ENGLISH)
        val strange = english.count { it.confidence < STRANGE && it.text.length > 1 }
        if (english.isNotEmpty() && strange < 2) return english
        return together(english, ocr.words(scan, Ocr.Language.ARABIC))
    }

    /** Arabic words replace what the English reader made of them; its numbers and names stay. */
    fun together(
        english: List<Word>,
        arabic: List<Word>,
    ): List<Word> {
        val added = arabic.filter { word -> word.text.any(::isArabic) && word.confidence >= NOISE && isBetter(word, english) }
        // What is left of an Arabic word in Latin letters says nothing. A number that is hard to read says at least that one stands there,
        // and the other sums may prove an amount.
        val kept =
            english.filter { word ->
                val least =
                    when {
                        word.text.matches(amount) -> 0
                        word.text.any(Char::isDigit) -> NOISE
                        else -> DOUBTFUL
                    }
                word.confidence >= least && added.none { it.share(word) > 0.5 }
            }
        return kept + added
    }

    private fun isBetter(
        word: Word,
        english: List<Word>,
    ): Boolean {
        val there = english.filter { word.share(it) > 0.5 || it.share(word) > QUARTER }
        // The other reader sees something wherever there is ink. Where it saw nothing, these are the edges of two words.
        if (there.isEmpty()) return word.confidence >= STRANGE
        // A clear number or a clear word is not Arabic, whatever is seen in it.
        return there.none {
            it.confidence >= GOOD && it.confidence >= word.confidence && it.text.count(
                Char::isLetterOrDigit,
            ) > 1
        }
    }

    private fun isArabic(letter: Char) = letter in 'ء'..'ي' || letter in '٠'..'٩'

    /** How much of [other] lies under this word, from 0 to 1. */
    private fun Word.share(other: Word): Double {
        val wide = min(right, other.right) - max(left, other.left)
        val high = min(bottom, other.bottom) - max(top, other.top)
        if (wide <= 0 || high <= 0) return 0.0
        return wide.toDouble() * high / ((other.right - other.left).toDouble() * (other.bottom - other.top))
    }
}
