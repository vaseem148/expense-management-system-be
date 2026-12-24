package masroof.service.files

import masroof.core.expense.PictureHash
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte

/** A picture without colour, one byte for each pixel: all that the reader and the hash of a picture need. */
class Grey(
    val width: Int,
    val height: Int,
    val pixels: ByteArray = ByteArray(width * height),
) {
    init {
        require(pixels.size == width * height) { "$width x $height does not fit ${pixels.size} pixels" }
    }

    operator fun get(
        x: Int,
        y: Int,
    ): Int = pixels[y * width + x].toInt() and 0xFF

    operator fun set(
        x: Int,
        y: Int,
        value: Int,
    ) {
        pixels[y * width + x] = value.toByte()
    }

    /** The mean of each cell when the picture is cut into [columns] x [rows]. */
    fun means(
        columns: Int,
        rows: Int,
    ): Array<DoubleArray> =
        Array(rows) { row ->
            val top = row * height / rows
            val bottom = maxOf(top + 1, (row + 1) * height / rows)
            DoubleArray(columns) { column ->
                val left = column * width / columns
                val right = maxOf(left + 1, (column + 1) * width / columns)
                var sum = 0L
                for (y in top until bottom) for (x in left until right) sum += this[x, y]
                sum.toDouble() / ((bottom - top) * (right - left))
            }
        }

    /**
     * 512 bits: is a cell darker than the one beside it, and than the one below it. The same photo in another size or compression keeps
     * nearly all of them, another photo of the same receipt does not.
     *
     * Null for a picture whose paper is one single white: that is no photo but the page of a program, and there two receipts of the same
     * shop differ in a few digits only. The hash would call them the same picture.
     */
    fun hash(): PictureHash? {
        if (isFlat() || width < CELLS || height < CELLS) return null
        val cells = means(CELLS + 1, CELLS + 1)
        val bits =
            sequence {
                for (y in 0 until CELLS) for (x in 0 until CELLS) yield(cells[y][x] > cells[y][x + 1])
                for (y in 0 until CELLS) for (x in 0 until CELLS) yield(cells[y][x] > cells[y + 1][x])
            }
        return PictureHash(
            bits
                .chunked(
                    4,
                ) { four -> four.fold(0) { digit, bit -> digit * 2 + if (bit) 1 else 0 }.toString(16) }
                .joinToString(""),
        )
    }

    private fun isFlat(): Boolean {
        val counts = IntArray(256)
        for (pixel in pixels) counts[pixel.toInt() and 0xFF]++
        val most = (1..254).maxOf { counts[it - 1] + counts[it] + counts[it + 1] }
        return most > pixels.size * FLAT
    }

    companion object {
        private const val CELLS = 16

        /** A photo has no three neighbouring greys that fill nearly half of it. */
        private const val FLAT = 0.45

        fun of(picture: BufferedImage): Grey {
            val grey = Grey(picture.width, picture.height)
            val direct = (picture.raster.dataBuffer as? DataBufferByte)?.data
            if (picture.type == BufferedImage.TYPE_3BYTE_BGR && direct != null &&
                direct.size == picture.width * picture.height * 3
            ) {
                for (index in grey.pixels.indices) {
                    grey.pixels[index] =
                        brightness(
                            direct[index * 3 + 2].toInt() and 0xFF,
                            direct[index * 3 + 1].toInt() and 0xFF,
                            direct[index * 3].toInt() and 0xFF,
                        )
                }
                return grey
            }
            val row = IntArray(picture.width)
            for (y in 0 until picture.height) {
                picture.getRGB(0, y, picture.width, 1, row, 0, picture.width)
                for (x in row.indices) {
                    val color = row[x]
                    grey.pixels[y * picture.width + x] =
                        brightness((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF)
                }
            }
            return grey
        }

        private fun brightness(
            red: Int,
            green: Int,
            blue: Int,
        ): Byte = ((red * 77 + green * 150 + blue * 29) shr 8).toByte()
    }
}
