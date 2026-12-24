package masroof.service.drawing

import java.text.Bidi

/**
 * Arabic for a PDF. A picture needs none of this, Java joins the letters there. PDFBox writes letter after letter from left to right, so
 * the letters have to come joined (each has up to four forms in Unicode) and in the order in which they stand on the paper.
 */
internal object ArabicForms {
    /** How many forms the letters from U+0621 and from U+0641 have; the forms follow each other from U+FE80. */
    private const val FROM_HAMZA = "12222424244444222244444444"
    private const val FROM_FEH = "4444444224"
    private const val LAM = '\u0644'
    private const val TATWEEL = '\u0640'

    /** Lam and one of the four alefs are written as one letter. */
    private val LAM_ALEF = mapOf('\u0622' to '\uFEF5', '\u0623' to '\uFEF7', '\u0625' to '\uFEF9', '\u0627' to '\uFEFB')

    private class Letter(
        val first: Char,
        val forms: Int,
    )

    private val letters: Map<Char, Letter> =
        buildMap {
            var form = '\uFE80'
            for ((start, counts) in listOf('\u0621' to FROM_HAMZA, '\u0641' to FROM_FEH)) {
                counts.forEachIndexed { index, count ->
                    put(start + index, Letter(form, count.digitToInt()))
                    form += count.digitToInt()
                }
            }
        }

    /** The text as it is printed from left to right. */
    fun printed(text: String): String {
        if (!text.hasArabic) return text
        val joined = join(text)
        val bidi = Bidi(joined, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        val runs =
            (0 until bidi.runCount).map {
                joined.substring(bidi.getRunStart(it), bidi.getRunLimit(it)) to
                    bidi.getRunLevel(it)
            }
        val order = runs.toTypedArray<Any>()
        Bidi.reorderVisually(ByteArray(runs.size) { runs[it].second.toByte() }, 0, order, 0, runs.size)
        return order.joinToString("") { run ->
            val (part, level) = run as Pair<*, *>
            if ((level as Int) % 2 == 0) part as String else turned(part as String)
        }
    }

    private fun turned(text: String): String =
        text
            .reversed()
            .map {
                when (it) {
                    '(' -> ')'
                    ')' -> '('
                    else -> it
                }
            }.joinToString("")

    fun join(text: String): String {
        val out = StringBuilder()
        var index = 0
        while (index < text.length) {
            val letter = letters[text[index]]
            if (letter == null) {
                out.append(text[index++])
                continue
            }
            val before = joinsNext(text.getOrNull(index - 1))
            val alef = if (text[index] == LAM) LAM_ALEF[text.getOrNull(index + 1)] else null
            if (alef != null) {
                out.append(if (before) alef + 1 else alef)
                index += 2
                continue
            }
            val after = letter.forms == 4 && joinsBefore(text.getOrNull(index + 1))
            // The order in Unicode: alone, end, beginning, middle.
            val form = (if (after) 2 else 0) + (if (before && letter.forms > 1) 1 else 0)
            out.append(letter.first + form)
            index++
        }
        return out.toString()
    }

    private fun joinsNext(letter: Char?): Boolean = letter == TATWEEL || letters[letter]?.forms == 4

    private fun joinsBefore(letter: Char?): Boolean = letter == TATWEEL || (letters[letter]?.forms ?: 0) > 1
}
