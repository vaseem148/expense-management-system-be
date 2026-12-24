package masroof.service.drawing

import java.awt.Font
import java.awt.font.FontRenderContext
import java.util.concurrent.ConcurrentHashMap

/** Paper with things on it, in units of its own (the width of a strip or of a page). The same sheet becomes a picture or a PDF. */
internal class Sheet(
    val width: Double,
    val height: Double,
    val marks: List<Mark>,
)

internal sealed interface Mark

internal enum class Align { LEFT, CENTER, RIGHT }

/** One line of text. [y] is the line on which the letters stand. */
internal data class Print(
    val text: String,
    val x: Double,
    val y: Double,
    val face: Face,
    val size: Double,
    val align: Align,
) : Mark

internal data class Stroke(
    val x: Double,
    val y: Double,
    val length: Double,
    val thickness: Double,
    val dashed: Boolean = false,
) : Mark

/** A filled box, black (0) to white (255). */
internal data class Shade(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
    val brightness: Int,
) : Mark

/** A font that lies in the repository, so that a receipt looks the same on every computer. */
internal data class Face(
    val name: String,
    val bold: Boolean = false,
) {
    private val file: String get() = "/fonts/$name-${if (bold) "Bold" else "Regular"}.ttf"

    fun bytes(): ByteArray =
        checkNotNull(Face::class.java.getResourceAsStream(file)) { "$file is missing" }.use { it.readAllBytes() }

    val font: Font get() = loaded.computeIfAbsent(this) { Font.createFont(Font.TRUETYPE_FONT, bytes().inputStream()) }

    fun widthOf(
        text: String,
        size: Double,
    ): Double = font.deriveFont(size.toFloat()).getStringBounds(text, MEASURE).width

    companion object {
        private val loaded = ConcurrentHashMap<Face, Font>()
        private val MEASURE = FontRenderContext(null, true, true)

        val TILLS = listOf("DMMono", "SometypeMono", "SplineSansMono")
        const val PAGE = "InstrumentSans"
        val ARABIC = listOf("Vazirmatn", "NotoKufiArabic")
    }
}

internal val String.hasArabic: Boolean get() = any { it in '\u0600'..'\u06FF' }
