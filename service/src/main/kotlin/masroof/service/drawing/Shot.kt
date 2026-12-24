package masroof.service.drawing

import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * How somebody held the phone over the paper. The zeros are a perfect photo; the demo uses small values, and the measurement of the
 * reader large ones.
 */
class Shot(
    val seed: Int = 0,
    /** Degrees, to the right. */
    val tilt: Double = 0.0,
    /** How much narrower the far end of the paper looks, as a share. */
    val lean: Double = 0.0,
    /** How much darker one side is than the other, as a share. */
    val light: Double = 0.0,
    /** How dark the shadow of the hand is that lies over a part of the paper. */
    val shadow: Double = 0.0,
    /** Radius in thousandths of the width. */
    val blur: Double = 0.0,
    /** Spread of the brightness of single pixels, of 255. */
    val noise: Double = 0.0,
    /** Creases across the paper. */
    val folds: Int = 0,
    /** The share of the paper's width that is outside the picture on the right. */
    val cutOff: Double = 0.0,
) {
    private val random = Random(seed)
    private val desk = DESKS[random.nextInt(DESKS.size)]
    private val waves =
        List(7) { Wave(random.nextDouble(9.0, 160.0), random.nextDouble(-3.0, 3.0), random.nextDouble(0.0, 2 * PI)) }
    private val lightFrom = random.nextDouble(0.0, 2 * PI)
    private val shadowFrom = random.nextDouble(-0.6, 0.6)
    private val shadowAt = random.nextDouble(0.35, 0.75)
    private val creases = List(folds) { random.nextDouble(0.2, 0.8) }

    /** The paper on a desk. [torn] gives a strip the teeth of the machine that cut it. */
    fun of(
        paper: BufferedImage,
        width: Int,
        height: Int,
        torn: Boolean,
    ): BufferedImage {
        val source = (paper.raster.dataBuffer as DataBufferByte).data
        val image = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
        val target = (image.raster.dataBuffer as DataBufferByte).data
        val turn = tilt * PI / 180
        val cos = cos(turn)
        val sin = sin(turn)
        val centerX = width / 2.0 + cutOff * paper.width
        val centerY = height / 2.0
        val teeth = if (torn) width / 110.0 else 0.0
        val soft = width / 40.0
        for (y in 0 until height) {
            for (x in 0 until width) {
                // From the photo back to the paper: undo the turn, then the lean (the far end is at the top).
                val dx = x - centerX
                val dy = y - centerY
                val turnedX = dx * cos + dy * sin
                val turnedY = -dx * sin + dy * cos
                val far = 1.0 + lean * turnedY / height
                val u = turnedX / far + paper.width / 2.0
                val v = turnedY / far + paper.height / 2.0
                val index = (y * width + x) * 3
                val bright = brightness(x.toDouble() / width, y.toDouble() / height)
                if (inside(u, v, paper, teeth)) {
                    val print = sample(source, paper.width, paper.height, u, v)
                    val value = print * bright * crease(v / paper.height)
                    target[index] = (value * 0.955).toInt().coerceIn(0, 255).toByte()
                    target[index + 1] = (value * 0.985).toInt().coerceIn(0, 255).toByte()
                    target[index + 2] = value.toInt().coerceIn(0, 255).toByte()
                } else {
                    val under = shadowOfPaper(u - soft / 3, v - soft / 2, paper, soft)
                    val wood = grain(x.toDouble() / width, y.toDouble() / width)
                    for (color in 0..2) {
                        target[index + color] = (desk[2 - color] * wood * bright * under).toInt().coerceIn(0, 255).toByte()
                    }
                }
            }
        }
        if (blur > 0) blurred(target, width, height, blur * width / 1000)
        if (noise > 0) noisy(target)
        return image
    }

    private fun inside(
        u: Double,
        v: Double,
        paper: BufferedImage,
        teeth: Double,
    ): Boolean {
        if (u < 0 || u >= paper.width - 1) return false
        val tooth = if (teeth > 0) abs(u % teeth - teeth / 2) else 0.0
        return v >= tooth && v < paper.height - 1 - tooth
    }

    /** The streaks of a wooden desk: a few long waves that never quite repeat. */
    private fun grain(
        x: Double,
        y: Double,
    ): Double = 1.0 + waves.sumOf { sin(y * it.across + x * it.along + it.start) } * 0.014

    /** Darker close to the edge of the paper, as if the light came from the upper left. */
    private fun shadowOfPaper(
        u: Double,
        v: Double,
        paper: BufferedImage,
        soft: Double,
    ): Double {
        val outside = maxOf(-u, u - paper.width, -v, v - paper.height, 0.0) / soft
        return 1 - 0.5 * exp(-outside * outside)
    }

    private fun brightness(
        x: Double,
        y: Double,
    ): Double {
        var value = 0.97 - light * (0.5 + 0.5 * (cos(lightFrom) * (x * 2 - 1) + sin(lightFrom) * (y * 2 - 1)))
        if (shadow > 0) {
            val into = (y - shadowAt - shadowFrom * (x - 0.5)) * 9
            value *= 1 - shadow / (1 + exp(-into))
        }
        return value
    }

    /** A crease is a thin dark line with a lighter one beside it. */
    private fun crease(v: Double): Double {
        var value = 1.0
        for (at in creases) {
            val distance = (v - at) * 160
            if (abs(distance) < 4) value *= 1 - 0.3 * exp(-distance * distance) + 0.06 * exp(-(distance - 1.6) * (distance - 1.6))
        }
        return value
    }

    /** The brightness between four pixels of the paper, which is grey. */
    private fun sample(
        source: ByteArray,
        width: Int,
        height: Int,
        u: Double,
        v: Double,
    ): Double {
        val x = floor(u).toInt()
        val y = floor(v).toInt()
        val right = u - x
        val down = v - y
        val x2 = min(x + 1, width - 1)
        val y2 = min(y + 1, height - 1)

        fun at(
            column: Int,
            row: Int,
        ) = (source[(row * width + column) * 3].toInt() and 0xFF).toDouble()
        return (at(x, y) * (1 - right) + at(x2, y) * right) * (1 - down) + (at(x, y2) * (1 - right) + at(x2, y2) * right) * down
    }

    private fun noisy(pixels: ByteArray) {
        val table =
            FloatArray(4096) { ((random.nextDouble() + random.nextDouble() + random.nextDouble() - 1.5) * 2 * noise).toFloat() }
        var state = seed * 7919 + 1
        for (index in pixels.indices step 3) {
            state = state * 1_103_515_245 + 12_345
            val change = table[(state ushr 16) and 4095]
            for (color in 0..2) {
                pixels[index + color] =
                    ((pixels[index + color].toInt() and 0xFF) + change).toInt().coerceIn(0, 255).toByte()
            }
        }
    }

    /** Twice the mean over a small window, first along the rows, then along the columns: close enough to a lens. */
    private fun blurred(
        pixels: ByteArray,
        width: Int,
        height: Int,
        radius: Double,
    ) {
        val whole = floor(radius).toInt()
        val part = radius - whole
        repeat(2) {
            smooth(pixels, width, height, 3, whole, part)
            smooth(pixels, height, width, width * 3, whole, part)
        }
    }

    /** One direction: [count] neighbours that are [step] bytes apart. */
    private fun smooth(
        pixels: ByteArray,
        count: Int,
        lines: Int,
        step: Int,
        whole: Int,
        part: Double,
    ) {
        val alongRows = step == 3
        val line = DoubleArray(count)
        val weight = 1 + 2 * (whole + part)
        for (number in 0 until lines) {
            for (color in 0..2) {
                val start = (if (alongRows) number * count * 3 else number * 3) + color
                for (index in 0 until count) line[index] = (pixels[start + index * step].toInt() and 0xFF).toDouble()

                fun at(index: Int) = line[index.coerceIn(0, count - 1)]
                var sum = 0.0
                for (index in -whole..whole) sum += at(index)
                for (index in 0 until count) {
                    val value = (sum + part * (at(index - whole - 1) + at(index + whole + 1))) / weight
                    pixels[start + index * step] = value.toInt().coerceIn(0, 255).toByte()
                    sum += at(index + whole + 1) - at(index - whole)
                }
            }
        }
    }

    private class Wave(
        val across: Double,
        val along: Double,
        val start: Double,
    )

    companion object {
        /** Oak, walnut, slate, linen and a blue table. */
        private val DESKS =
            listOf(
                intArrayOf(176, 138, 98),
                intArrayOf(104, 74, 54),
                intArrayOf(92, 98, 104),
                intArrayOf(196, 184, 164),
                intArrayOf(70, 92, 118),
            )
    }
}
