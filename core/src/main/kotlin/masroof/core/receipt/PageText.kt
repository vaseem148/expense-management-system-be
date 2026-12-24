package masroof.core.receipt

import kotlin.math.max
import kotlin.math.min

/**
 * A word on a page: where it stands (in any unit, y grows downwards), and how sure the recogniser is of it, from 0 to 100. The letters of
 * a word are in the order in which one reads them, also in Arabic.
 */
data class Word(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Int = 100,
) {
    val height: Int get() = bottom - top
}

/** The text of a page, whoever found it: a recogniser in a picture, or PDFBox in a PDF. */
class PageText(
    words: List<Word>,
) {
    val rows: List<Row> = rowsOf(words.filter { it.text.isNotBlank() })

    val isEmpty: Boolean get() = rows.isEmpty()

    private companion object {
        /**
         * From left to right every word joins the row whose last word stands at the same height, so a row may climb a little on a page that
         * is not quite straight.
         */
        fun rowsOf(words: List<Word>): List<Row> {
            val rows = mutableListOf<MutableList<Word>>()
            for (word in words.sortedBy(Word::left)) {
                val row = rows.maxByOrNull { sharedHeight(it.last(), word) }?.takeIf { sharedHeight(it.last(), word) >= 0.5 }
                if (row == null) rows += mutableListOf(word) else row += word
            }
            return rows.map(::Row).sortedBy { row -> row.words.sumOf { it.top + it.bottom } / row.words.size }
        }

        /** The share of the smaller word that stands beside the other one. */
        fun sharedHeight(
            a: Word,
            b: Word,
        ): Double = (min(a.bottom, b.bottom) - max(a.top, b.top)).toDouble() / max(1, min(a.height, b.height))
    }
}

/** One line of the paper, over its whole width: a label on one side and its amount on the other are in the same row. */
class Row(
    val words: List<Word>,
) {
    val height: Int = words.map(Word::height).sorted()[words.size / 2]

    /** The words from left to right, as one reads English. */
    val text: String = words.joinToString(" ") { Letters.plain(it.text) }

    /** For comparing: from left to right for English, and from right to left for Arabic. */
    internal val english: List<String> = words.flatMap { Letters.words(it.text) }
    internal val arabic: List<String> = words.reversed().flatMap { Letters.words(it.text) }
    internal val hasArabic: Boolean = english.any { word -> word.any { it in 'ء'..'ي' } }

    override fun toString(): String = text
}
