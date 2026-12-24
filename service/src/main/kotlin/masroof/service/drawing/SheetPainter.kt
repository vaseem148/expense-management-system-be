package masroof.service.drawing

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.font.TextLayout
import java.awt.geom.Line2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.roundToInt
import kotlin.time.Instant

internal object SheetPainter {
    /** Black on white, [scale] pixels for one unit of the sheet. */
    fun picture(
        sheet: Sheet,
        scale: Double,
    ): BufferedImage {
        val image =
            BufferedImage((sheet.width * scale).roundToInt(), (sheet.height * scale).roundToInt(), BufferedImage.TYPE_3BYTE_BGR)
        val graphics = image.createGraphics()
        graphics.color = Color.WHITE
        graphics.fillRect(0, 0, image.width, image.height)
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        graphics.scale(scale, scale)
        for (mark in sheet.marks) {
            when (mark) {
                is Print -> {
                    graphics.color = Color.BLACK
                    if (mark.text.isNotBlank()) {
                        val layout =
                            TextLayout(mark.text, mark.face.font.deriveFont(mark.size.toFloat()), graphics.fontRenderContext)
                        layout.draw(graphics, left(mark, layout.advance.toDouble()).toFloat(), mark.y.toFloat())
                    }
                }

                is Stroke -> {
                    graphics.color = Color.BLACK
                    graphics.stroke = stroke(mark)
                    graphics.draw(Line2D.Double(mark.x, mark.y, mark.x + mark.length, mark.y))
                }

                is Shade -> {
                    graphics.color = Color(mark.brightness, mark.brightness, mark.brightness)
                    graphics.fill(Rectangle2D.Double(mark.x, mark.y, mark.width, mark.height))
                }
            }
        }
        graphics.dispose()
        return image
    }

    private fun left(
        mark: Print,
        width: Double,
    ): Double =
        when (mark.align) {
            Align.LEFT -> mark.x
            Align.CENTER -> mark.x - width / 2
            Align.RIGHT -> mark.x - width
        }

    private fun stroke(mark: Stroke): BasicStroke {
        val dash = if (mark.dashed) floatArrayOf(DASH, DASH) else null
        return BasicStroke(mark.thickness.toFloat(), BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, dash, 0f)
    }

    /**
     * One page with real text in it. [made] stands in the file as the moment of its making: the same receipt is the same file, down to the
     * last byte, so that taking it twice is noticed.
     */
    fun pdf(
        sheet: Sheet,
        title: String,
        made: Instant,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(sheet.width.toFloat(), sheet.height.toFloat()))
            document.addPage(page)
            val fonts = mutableMapOf<Face, PDFont>()
            PDPageContentStream(document, page).use { content ->
                for (mark in sheet.marks) {
                    when (mark) {
                        is Print -> {
                            if (mark.text.isNotBlank()) {
                                val font =
                                    fonts.getOrPut(mark.face) {
                                        PDType0Font.load(document, mark.face.bytes().inputStream(), true)
                                    }
                                val text = ArabicForms.printed(mark.text)
                                val width = font.getStringWidth(text) / 1000.0 * mark.size
                                content.beginText()
                                content.setNonStrokingColor(0f)
                                content.setFont(font, mark.size.toFloat())
                                content.newLineAtOffset(left(mark, width).toFloat(), (sheet.height - mark.y).toFloat())
                                content.showText(text)
                                content.endText()
                            }
                        }

                        is Stroke -> {
                            content.setLineWidth(mark.thickness.toFloat())
                            content.setLineDashPattern(if (mark.dashed) floatArrayOf(DASH, DASH) else floatArrayOf(), 0f)
                            content.moveTo(mark.x.toFloat(), (sheet.height - mark.y).toFloat())
                            content.lineTo((mark.x + mark.length).toFloat(), (sheet.height - mark.y).toFloat())
                            content.stroke()
                        }

                        is Shade -> {
                            content.setNonStrokingColor(mark.brightness / 255f)
                            content.addRect(
                                mark.x.toFloat(),
                                (sheet.height - mark.y - mark.height).toFloat(),
                                mark.width.toFloat(),
                                mark.height.toFloat(),
                            )
                            content.fill()
                        }
                    }
                }
            }
            document.documentInformation.title = title
            document.documentInformation.producer = "Masroof"
            document.documentInformation.creationDate =
                Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = made.toEpochMilliseconds() }
            document.documentId = made.toEpochMilliseconds()
            document.save(out)
        }
        return out.toByteArray()
    }

    private const val DASH = 4f
}
