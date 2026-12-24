package masroof.service.reading

import masroof.service.files.Grey
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Makes a photo of a receipt look as if it came from a scanner: only the paper, straight, with letters of a size that the recogniser likes,
 * black on white whatever the light was.
 */
internal object Scan {
    /** Degrees. Somebody who holds the phone further away than this turned the picture, and that is found out in another way. */
    private const val MOST_TILT = 14.0

    /** The recogniser reads best when small letters are about this high. */
    private const val LETTER = 26.0
    private const val MOST_PIXELS = 9_000_000.0

    fun of(photo: Grey): Grey {
        val calm = if (photo.grain() > ROUGH) photo.softened() else photo
        val sheet = PaperSheet.findIn(calm)
        val flat = flattened(calm, sheet)
        val print = Print.of(flat)
        val tilt = tilt(print)
        val size = print.letterHeight()
        var scale = if (size == null) 1.0 else (LETTER / size).coerceIn(0.6, 2.4)
        val area = (sheet.right - sheet.left).toDouble() * (sheet.bottom - sheet.top)
        scale = min(scale, sqrt(MOST_PIXELS / max(1.0, area)))
        return straightened(flat, sheet, tilt, scale)
    }

    /**
     * Every pixel divided by the brightness of the paper around it: shadows and lamps are gone then. What lies outside of the paper
     * becomes white.
     */
    private fun flattened(
        photo: Grey,
        sheet: PaperSheet,
    ): Grey {
        val light = sheet.light
        val cell = sheet.cell
        // How bright the paper itself is after the division, and how dark the ink is, over the whole paper.
        val counts = IntArray(301)
        val ratio = ShortArray(photo.width * photo.height) { -1 }
        for (y in sheet.top until sheet.bottom) {
            val from = sheet.leftAt(y)
            val to = sheet.rightAt(y)
            if (from >= to) continue
            val gridY = (y.toDouble() / cell - 0.5).coerceIn(0.0, light.size - 1.0)
            val above = gridY.toInt()
            val below = min(above + 1, light.size - 1)
            val down = gridY - above
            for (x in from until to) {
                val gridX = (x.toDouble() / cell - 0.5).coerceIn(0.0, light[0].size - 1.0)
                val left = gridX.toInt()
                val right = min(left + 1, light[0].size - 1)
                val across = gridX - left
                val paper =
                    (light[above][left] * (1 - across) + light[above][right] * across) * (1 - down) +
                        (light[below][left] * (1 - across) + light[below][right] * across) * down
                val value = min(300.0, photo[x, y] * 200.0 / max(8.0, paper)).toInt()
                ratio[y * photo.width + x] = value.toShort()
                counts[value]++
            }
        }
        val white = (100..300).maxBy { counts[it] }
        val dark = max(counts.sum() / 60, 1)
        var ink = 0
        var seen = 0
        while (ink < 300 && seen + counts[ink] < dark) seen += counts[ink++]
        // Pale print is made black, but an empty paper must not turn into black dust.
        val low = min(ink.toDouble(), white * 0.72)
        val high = low + (white - low) * 0.86
        val clean = Grey(photo.width, photo.height)
        for (index in ratio.indices) {
            val value = ratio[index].toInt()
            clean.pixels[index] =
                if (value < 0) -1 else ((value - low) * 255 / (high - low)).toInt().coerceIn(0, 255).toByte()
        }
        return clean
    }

    /** The angle at which the rows of print are the sharpest: then the ink of a line falls into few rows of pixels. */
    private fun tilt(print: Print): Double {
        if (print.count < 200) return 0.0
        val coarse = steps(-MOST_TILT, MOST_TILT, 1.0).maxBy { print.sharpness(it) }
        val finer = steps(coarse - 0.8, coarse + 0.8, 0.2).maxBy { print.sharpness(it) }
        return steps(finer - 0.15, finer + 0.15, 0.05).maxBy { print.sharpness(it) }
    }

    private fun steps(
        from: Double,
        to: Double,
        step: Double,
    ): List<Double> = List(((to - from) / step).roundToInt() + 1) { from + it * step }

    /** Turned, in the wanted size, and with a white border around the paper. */
    private fun straightened(
        flat: Grey,
        sheet: PaperSheet,
        tilt: Double,
        scale: Double,
    ): Grey {
        val turn = tilt * PI / 180
        val cos = cos(turn)
        val sin = sin(turn)
        val corners = sheet.outline.map { (x, y) -> (x * cos + y * sin) to (-x * sin + y * cos) }
        val left = corners.minOf { it.first } - BORDER
        val top = corners.minOf { it.second } - BORDER
        val width = ((corners.maxOf { it.first } + BORDER - left) * scale).roundToInt()
        val height = ((corners.maxOf { it.second } + BORDER - top) * scale).roundToInt()
        val straight = Grey(width, height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val u = x / scale + left
                val v = y / scale + top
                straight[x, y] = flat.between(u * cos - v * sin, u * sin + v * cos)
            }
        }
        return straight
    }

    private const val BORDER = 24.0

    /** Of 255: more than this and single pixels look like dust. */
    private const val ROUGH = 5.0
}

/** The brightness between four pixels; white outside of the picture. */
internal fun Grey.between(
    x: Double,
    y: Double,
): Int {
    if (x < 0 || y < 0 || x >= width - 1 || y >= height - 1) return 255
    val left = x.toInt()
    val top = y.toInt()
    val across = x - left
    val down = y - top
    val index = top * width + left
    val a = pixels[index].toInt() and 0xFF
    val b = pixels[index + 1].toInt() and 0xFF
    val c = pixels[index + width].toInt() and 0xFF
    val d = pixels[index + width + 1].toInt() and 0xFF
    return ((a * (1 - across) + b * across) * (1 - down) + (c * (1 - across) + d * across) * down).roundToInt()
}

/** How much neighbouring pixels differ where nothing is printed: the noise of the camera. */
internal fun Grey.grain(): Double {
    val counts = IntArray(256)
    var pairs = 0
    for (y in 1 until height step 3) {
        for (x in 1 until width step 2) {
            // The difference to the mean of both sides, so that a slope is no noise.
            counts[abs(2 * this[x, y] - this[x - 1, y] - this[min(x + 1, width - 1), y]) / 2]++
            pairs++
        }
    }
    var seen = 0
    for (difference in 0..255) {
        seen += counts[difference]
        if (seen * 2 >= pairs) return difference.toDouble()
    }
    return 0.0
}

/** Each pixel with its eight neighbours (1 2 1): takes the noise away and leaves the letters. */
internal fun Grey.softened(): Grey {
    val soft = Grey(width, height, pixels.copyOf())
    for (y in 1 until height - 1) {
        for (x in 1 until width - 1) {
            val sum =
                this[x - 1, y - 1] + 2 * this[x, y - 1] + this[x + 1, y - 1] +
                    2 * this[x - 1, y] + 4 * this[x, y] + 2 * this[x + 1, y] +
                    this[x - 1, y + 1] + 2 * this[x, y + 1] + this[x + 1, y + 1]
            soft[x, y] = sum / 16
        }
    }
    return soft
}

/** The black pixels of a cleaned picture. */
internal class Print private constructor(
    private val xs: IntArray,
    private val ys: IntArray,
    val count: Int,
    private val width: Int,
    private val height: Int,
    private val clean: Grey,
) {
    /** How unevenly the ink is spread over the rows when the picture is turned by this many degrees. */
    fun sharpness(degrees: Double): Double {
        val turn = degrees * PI / 180
        val cos = (cos(turn) * 1024).toInt()
        val sin = (sin(turn) * 1024).toInt()
        val offset = (width * abs(sin)) / 1024 + 2
        val rows = IntArray(height + 2 * offset + 4)
        for (index in 0 until count) rows[(ys[index] * cos - xs[index] * sin) / 1024 + offset]++
        var sum = 0.0
        for (index in 1 until rows.size) {
            val step = (rows[index] - rows[index - 1]).toDouble()
            sum += step * step
        }
        return sum
    }

    /** The usual height of what hangs together: most of it is small letters and digits. Null when there is too little. */
    fun letterHeight(): Double? {
        val seen = BooleanArray(clean.width * clean.height)
        val heights = mutableListOf<Int>()
        val todo = IntArray(clean.width * clean.height / 4 + 16)
        for (start in seen.indices) {
            if (seen[start] || !isInk(start)) continue
            var size = 0
            var waiting = 0
            var top = Int.MAX_VALUE
            var bottom = 0
            var left = Int.MAX_VALUE
            var right = 0
            todo[waiting++] = start
            seen[start] = true
            while (waiting > 0) {
                val at = todo[--waiting]
                val x = at % clean.width
                val y = at / clean.width
                size++
                top = min(top, y)
                bottom = max(bottom, y)
                left = min(left, x)
                right = max(right, x)
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx < 0 || ny < 0 || nx >= clean.width || ny >= clean.height) continue
                        val next = ny * clean.width + nx
                        if (!seen[next] && isInk(next) && waiting < todo.size) {
                            seen[next] = true
                            todo[waiting++] = next
                        }
                    }
                }
            }
            val high = bottom - top + 1
            val wide = right - left + 1
            // Dots, dashes, lines and the edge of the paper are no letters.
            if (size >= 12 && high in 7..120 && wide < high * 6 && high < wide * 8) heights += high
        }
        if (heights.size < 25) return null
        return heights.sorted()[heights.size / 2].toDouble()
    }

    private fun isInk(index: Int) = (clean.pixels[index].toInt() and 0xFF) < INK

    companion object {
        private const val INK = 128

        fun of(clean: Grey): Print {
            // Half of the rows and columns say just as much about the angle.
            val xs = IntArray(clean.width * clean.height / 4 + 1)
            val ys = IntArray(xs.size)
            var count = 0
            for (y in 0 until clean.height / 2) {
                for (x in 0 until clean.width / 2) {
                    if (clean[x * 2, y * 2] < INK) {
                        xs[count] = x
                        ys[count] = y
                        count++
                    }
                }
            }
            return Print(xs, ys, count, clean.width / 2, clean.height / 2, clean)
        }
    }
}
