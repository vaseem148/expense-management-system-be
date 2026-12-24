package masroof.service.reading

import masroof.core.receipt.PageText
import masroof.core.receipt.ReaderHints
import masroof.core.receipt.ReceiptFields
import masroof.core.receipt.ReceiptReader
import masroof.core.receipt.Word
import masroof.service.files.FileType
import masroof.service.files.Grey
import masroof.service.files.PdfFile
import masroof.service.files.Pictures

/** Our own reader: without a key, without a service, without a network. */
class OwnReader(
    private val ocr: Ocr,
) {
    class Result(
        val fields: ReceiptFields,
        /** The PDF said it itself; nothing had to be recognised in a picture. */
        val fromText: Boolean,
        val pages: List<PageText>,
    )

    fun read(
        type: FileType,
        bytes: ByteArray,
        hints: ReaderHints,
    ): Result =
        when (type) {
            FileType.PDF -> {
                PdfFile.open(bytes).use { pdf ->
                    val text = PdfWords.of(pdf)
                    if (text != null) return result(text, hints, fromText = true)
                    result((0 until pdf.pages).map { wordsIn(Grey.of(pdf.picture(it))) }, hints, fromText = false)
                }
            }

            FileType.JPEG, FileType.PNG -> {
                result(listOf(wordsIn(Grey.of(Pictures.open(bytes, type)))), hints, fromText = false)
            }
        }

    private fun result(
        pages: List<PageText>,
        hints: ReaderHints,
        fromText: Boolean,
    ) = Result(ReceiptReader(hints).read(pages), fromText, pages)

    private fun wordsIn(photo: Grey): PageText {
        val upright = ScannedWords.of(Scan.of(photo), ocr)
        if (upright.sense() >= SENSIBLE) return PageText(upright)
        // Hardly a word: the picture lies on its side or stands on its head, or there is nothing to read in it.
        var best = upright
        for (quarters in 1..3) {
            val turned = ScannedWords.of(Scan.of(photo.turned(quarters)), ocr)
            if (turned.sense() > best.sense()) best = turned
            if (best.sense() >= SENSIBLE) break
        }
        return PageText(best)
    }

    /** How many letters and digits the recogniser is sure of. */
    private fun List<Word>.sense(): Int =
        filter { it.confidence >= 80 && it.text.length > 2 }.sumOf { it.text.count(Char::isLetterOrDigit) }

    private companion object {
        const val SENSIBLE = 40
    }
}

/** Turned to the right by this many quarters. */
internal fun Grey.turned(quarters: Int): Grey {
    if (quarters % 4 == 0) return this
    val sideways = quarters % 2 != 0
    val turned = Grey(if (sideways) height else width, if (sideways) width else height)
    for (y in 0 until height) {
        for (x in 0 until width) {
            when (quarters % 4) {
                1 -> turned[height - 1 - y, x] = this[x, y]
                2 -> turned[width - 1 - x, height - 1 - y] = this[x, y]
                else -> turned[y, width - 1 - x] = this[x, y]
            }
        }
    }
    return turned
}
