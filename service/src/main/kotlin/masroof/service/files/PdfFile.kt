package masroof.service.files

import org.apache.pdfbox.Loader
import org.apache.pdfbox.contentstream.operator.Operator
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDResources
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.rendering.PageDrawer
import org.apache.pdfbox.rendering.PageDrawerParameters
import java.awt.image.BufferedImage
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * A PDF that somebody sent. It is a program that a stranger wrote, so it gets limits: pages, what it unpacks to, the pictures in
 * it, and the time that drawing may take.
 */
class PdfFile private constructor(
    val document: PDDocument,
    private val patience: Duration,
) : AutoCloseable {
    val pages: Int get() = document.numberOfPages

    /** A page as a picture, as wide as [Pictures.LARGE_WIDTH] unless the paper is a small one. */
    fun picture(page: Int): BufferedImage {
        val sheet = document.getPage(page)
        val sideways = sheet.rotation % 180 != 0
        val box = sheet.cropBox
        val width = (if (sideways) box.height else box.width).toDouble()
        val height = (if (sideways) box.width else box.height).toDouble()
        if (!(width >= SMALLEST_SIDE && height >= SMALLEST_SIDE)) throw unreadable()
        val scale = minOf(FINEST, Pictures.LARGE_WIDTH / width, sqrt(MOST_PIXELS / (width * height)))
        return reading {
            PatientRenderer(document, TimeSource.Monotonic.markNow() + patience)
                .renderImage(page, scale.toFloat(), ImageType.RGB)
        }
    }

    override fun close() = document.close()

    companion object {
        const val MOST_PAGES = 5

        /** Points. A receipt narrower than a centimetre is none. */
        private const val SMALLEST_SIDE = 28.0

        /** 288 dots per inch. */
        private const val FINEST = 4.0
        private const val MOST_PIXELS = 6_000_000.0
        private const val MOST_PIXELS_IN_PICTURES = 50_000_000L
        private const val DEEPEST_FORM = 4

        fun open(
            bytes: ByteArray,
            patience: Duration = 15.seconds,
        ): PdfFile {
            if (isCutOff(bytes) || PackedStreams.tooLarge(bytes)) throw unreadable()
            val document = reading { Loader.loadPDF(bytes) }
            try {
                val pages = reading { document.numberOfPages }
                if (pages > MOST_PAGES) throw RefusedFile(RefusedFile.Code.unreadable_file, MOST_PAGES.toLong())
                if (pages < 1) throw unreadable()
                val pixels = reading { document.pages.sumOf { pixelsInPictures(it.resources, 0) } }
                if (pixels > MOST_PIXELS_IN_PICTURES) throw unreadable()
                return PdfFile(document, patience)
            } catch (refused: RefusedFile) {
                document.close()
                throw refused
            }
        }

        /** PDFBox makes something of half a file, even when pages are missing. Every whole one ends with this mark. */
        private fun isCutOff(bytes: ByteArray): Boolean {
            val from = max(0, bytes.size - 1024)
            return "%%EOF" !in String(bytes, from, bytes.size - from, Charsets.ISO_8859_1)
        }

        /** PDFBox answers damaged files with many kinds of exceptions; one of them says that a password is needed. */
        fun <T> reading(block: () -> T): T =
            try {
                block()
            } catch (refused: RefusedFile) {
                throw refused
            } catch (broken: Exception) {
                throw RefusedFile(RefusedFile.Code.unreadable_file, cause = broken)
            } catch (broken: StackOverflowError) {
                throw RefusedFile(RefusedFile.Code.unreadable_file, cause = broken)
            }

        private fun unreadable() = RefusedFile(RefusedFile.Code.unreadable_file)

        private fun pixelsInPictures(
            resources: PDResources?,
            depth: Int,
        ): Long {
            if (resources == null || depth > DEEPEST_FORM) return 0
            return resources.xObjectNames.sumOf { name: COSName ->
                when (val thing = resources.getXObject(name)) {
                    is PDImageXObject -> max(0, thing.width).toLong() * max(0, thing.height)
                    is PDFormXObject -> pixelsInPictures(thing.resources, depth + 1)
                    else -> 0L
                }
            }
        }
    }
}

/** Looks at the clock before every step of a page, so that an endless drawing ends. */
private class PatientRenderer(
    document: PDDocument,
    private val end: TimeMark,
) : PDFRenderer(document) {
    init {
        isSubsamplingAllowed = true
    }

    override fun createPageDrawer(parameters: PageDrawerParameters): PageDrawer =
        object : PageDrawer(parameters) {
            override fun processOperator(
                operator: Operator,
                operands: List<COSBase>,
            ) {
                if (end.hasPassedNow()) throw RefusedFile(RefusedFile.Code.unreadable_file)
                super.processOperator(operator, operands)
            }
        }
}
