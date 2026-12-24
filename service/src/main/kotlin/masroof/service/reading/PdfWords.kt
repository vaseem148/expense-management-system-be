package masroof.service.reading

import masroof.core.receipt.PageText
import masroof.core.receipt.Word
import masroof.service.files.PdfFile
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition
import java.io.Writer
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The text that a PDF carries. Nothing has to be recognised there: a program wrote every letter, and it stands exactly where it is printed. */
internal object PdfWords {
    /** Less than this is no text layer but the stamp of a scanner. */
    private const val LEAST_CHARACTERS = 25

    /** An invoice has some thousand characters; a book is none. */
    private const val MOST_CHARACTERS = 40_000

    /** Null when the PDF is only a picture. */
    fun of(
        pdf: PdfFile,
        patience: Duration = 10.seconds,
    ): List<PageText>? {
        val end = TimeSource.Monotonic.markNow() + patience
        val pages =
            (1..pdf.pages).map { page ->
                val words = Words { end.hasPassedNow() }
                PdfFile.reading {
                    words.startPage = page
                    words.endPage = page
                    words.writeText(pdf.document, Writer.nullWriter())
                }
                PageText(words.found)
            }
        val characters =
            pages.sumOf { page ->
                page.rows.sumOf { row -> row.words.sumOf { word -> word.text.count(Char::isLetterOrDigit) } }
            }
        return pages.takeIf { characters >= LEAST_CHARACTERS }
    }

    private class Words(
        private val isLate: () -> Boolean,
    ) : PDFTextStripper() {
        val found = mutableListOf<Word>()
        private var characters = 0

        init {
            sortByPosition = true
        }

        override fun processOperator(
            operator: Operator,
            operands: List<COSBase>,
        ) {
            if (isLate() || characters > MOST_CHARACTERS) return
            super.processOperator(operator, operands)
        }

        override fun processTextPosition(text: TextPosition) {
            characters++
            super.processTextPosition(text)
        }

        /** Called for each word, with Arabic already in the order in which it is read. */
        override fun writeString(
            text: String,
            positions: List<TextPosition>,
        ) {
            if (text.isBlank() || positions.isEmpty()) return
            found +=
                Word(
                    text = text.trim(),
                    left = scaled(positions.minOf { it.xDirAdj }),
                    top = scaled(positions.minOf { it.yDirAdj - it.fontSizeInPt * CAPITAL }),
                    right = scaled(positions.maxOf { it.xDirAdj + it.widthDirAdj }),
                    bottom = scaled(positions.maxOf { it.yDirAdj }),
                )
        }

        private fun scaled(points: Float): Int = (points * 10).roundToInt()
    }

    /** The height of a capital letter, as a share of the size of its font. */
    private const val CAPITAL = 0.7f
}
