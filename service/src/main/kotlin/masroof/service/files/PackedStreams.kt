package masroof.service.files

import java.io.IOException
import java.io.InputStream
import java.util.zip.InflaterInputStream

/**
 * A few kilobytes of a PDF can unpack into gigabytes. So everything in it that is packed is unpacked once into nothing, only to
 * count it, before PDFBox does the same into memory.
 */
internal object PackedStreams {
    private const val MOST_BYTES = 80L * 1024 * 1024

    /** Packed, and packed again. Nobody honest goes further. */
    private const val DEEPEST = 3
    private val START = "stream".toByteArray()

    fun tooLarge(
        bytes: ByteArray,
        most: Long = MOST_BYTES,
    ): Boolean {
        var left = most
        var at = nextStream(bytes, 0)
        while (at >= 0 && left >= 0) {
            val begin = at
            left -= unpackedSize({ bytes.inputStream(begin, bytes.size - begin) }, 0, left)
            at = nextStream(bytes, at)
        }
        return left < 0
    }

    /** The first byte after the next word "stream" and its line break, or -1. */
    private fun nextStream(
        bytes: ByteArray,
        from: Int,
    ): Int {
        for (at in from..bytes.size - START.size) {
            if (bytes[at] != START[0] || !START.indices.all { bytes[at + it] == START[it] }) continue
            var after = at + START.size
            while (after < bytes.size && (bytes[after] == '\r'.code.toByte() || bytes[after] == '\n'.code.toByte())) after++
            return after
        }
        return -1
    }

    /** What the stream unpacks to, together with what that unpacks to if it is packed again. */
    private fun unpackedSize(
        open: () -> InputStream,
        depth: Int,
        most: Long,
    ): Long {
        if (!looksPacked(open())) return 0
        if (depth == DEEPEST) return most + 1
        val unpacked = { InflaterInputStream(open()) }
        val size = count(unpacked(), most)
        return if (size > most) size else size + unpackedSize(unpacked, depth + 1, most - size)
    }

    /** Every zlib stream begins with 0x?8, and its first two bytes can be divided by 31. */
    private fun looksPacked(stream: InputStream): Boolean =
        try {
            val first = stream.use { it.readNBytes(2) }.map { it.toInt() and 0xFF }
            first.size == 2 && first[0] and 0x0F == 8 && (first[0] * 256 + first[1]) % 31 == 0
        } catch (_: IOException) {
            false
        }

    private fun count(
        stream: InputStream,
        most: Long,
    ): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        try {
            stream.use {
                while (total <= most) {
                    val read = it.read(buffer)
                    if (read < 0) break
                    total += read
                }
            }
        } catch (_: IOException) {
            // Damaged, or not packed after all: PDFBox will find out.
        }
        return total
    }
}
