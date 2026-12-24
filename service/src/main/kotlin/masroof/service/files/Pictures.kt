package masroof.service.files

import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.jpeg.JpegDirectory
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageReader
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pictures in and out, for a server with 512 MB: the size is read from the header before anything is decoded, a very large
 * photo is decoded with fewer pixels, and what comes out is upright, white where it was transparent, and carries no data of
 * the camera.
 */
object Pictures {
    const val LARGE_WIDTH = 1600
    const val SMALL_WIDTH = 480

    /** A phone makes 12 to 50 million pixels. Beyond that somebody wants to fill the memory. */
    private const val MOST_PIXELS = 50_000_000L

    /** Three bytes each while a picture is being made smaller. */
    private const val DECODED_PIXELS = 16_000_000L

    /** 1600 wide and more than twice as high: the longest strip that is kept at full width. */
    private const val LARGE_PIXELS = 6_000_000L

    init {
        ImageIO.setUseCache(false)
    }

    /** The picture as it is kept: upright and at most [LARGE_WIDTH] wide. */
    fun open(
        bytes: ByteArray,
        type: FileType,
    ): BufferedImage {
        val camera = CameraData.of(bytes)
        val reader = ImageIO.getImageReadersByFormatName(type.name).next()
        try {
            reader.setInput(MemoryCacheImageInputStream(ByteArrayInputStream(bytes)), true, true)
            var cutOff = false
            // Java fills the rest of a damaged photo with grey and only mentions it.
            reader.addIIOReadWarningListener { _, warning ->
                if (warning.contains("premature end", ignoreCase = true)) {
                    cutOff =
                        true
                }
            }
            val raw = decode(reader, camera.progressive)
            if (cutOff) throw RefusedFile(RefusedFile.Code.unreadable_file)
            return upright(raw, camera.orientation)
        } catch (refused: RefusedFile) {
            throw refused
        } catch (broken: Exception) {
            // The decoders of Java answer damaged files with many kinds of exceptions, not only with IOException.
            throw RefusedFile(RefusedFile.Code.unreadable_file, cause = broken)
        } finally {
            reader.dispose()
        }
    }

    private fun decode(
        reader: ImageReader,
        progressive: Boolean,
    ): BufferedImage {
        val pixels = reader.getWidth(0).toLong() * reader.getHeight(0)
        // The decoder keeps a progressive JPEG in memory as a whole, however few of its pixels are asked for.
        if (pixels < 1 || pixels > (if (progressive) MOST_PIXELS / 2 else MOST_PIXELS)) {
            throw RefusedFile(RefusedFile.Code.unreadable_file)
        }
        val step = ceil(sqrt(pixels.toDouble() / DECODED_PIXELS)).toInt().coerceAtLeast(1)
        val param = reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }
        return reader.read(0, param)
    }

    /** Turns the picture upright and makes it as small as `large` is; never larger than it was. */
    private fun upright(
        raw: BufferedImage,
        orientation: Int,
    ): BufferedImage {
        val sideways = orientation in 5..8
        val width = if (sideways) raw.height else raw.width
        val height = if (sideways) raw.width else raw.height
        val scale = minOf(1.0, LARGE_WIDTH / width.toDouble(), sqrt(LARGE_PIXELS / (width.toDouble() * height)))
        return draw(
            raw,
            max(1, (width * scale).roundToInt()),
            max(1, (height * scale).roundToInt()),
            uprightTransform(orientation),
        )
    }

    fun resize(
        picture: BufferedImage,
        width: Int,
    ): BufferedImage {
        val target = min(width, picture.width)
        val height = max(1, (picture.height.toDouble() * target / picture.width).roundToInt())
        return draw(picture, target, height, AffineTransform())
    }

    /** Halves the picture until less than half is left to do: every pixel counts, so thin print does not fall apart. */
    private fun draw(
        source: BufferedImage,
        width: Int,
        height: Int,
        turn: AffineTransform,
    ): BufferedImage {
        val sideways = turn.shearX != 0.0
        var current = source
        while (current.width >= 2 * (if (sideways) height else width) &&
            current.height >= 2 * (if (sideways) width else height)
        ) {
            current = paint(current, current.width / 2, current.height / 2, AffineTransform())
        }
        return paint(current, width, height, turn)
    }

    private fun paint(
        source: BufferedImage,
        width: Int,
        height: Int,
        turn: AffineTransform,
    ): BufferedImage {
        val target = BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)
        val graphics = target.createGraphics()
        graphics.color = Color.WHITE
        graphics.fillRect(0, 0, width, height)
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        // From pixels of the source to the unit square, turned there, and out to pixels of the target.
        val transform = AffineTransform.getScaleInstance(width.toDouble(), height.toDouble())
        transform.concatenate(turn)
        transform.scale(1.0 / source.width, 1.0 / source.height)
        graphics.drawImage(source, transform, null)
        graphics.dispose()
        return target
    }

    /** The eight ways in which a camera can have been held (EXIF), as a movement of the unit square. */
    private fun uprightTransform(orientation: Int): AffineTransform =
        when (orientation) {
            2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, 1.0, 0.0)
            3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, 1.0, 1.0)
            4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, 1.0)
            5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
            6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, 1.0, 0.0)
            7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, 1.0, 1.0)
            8 -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, 1.0)
            else -> AffineTransform()
        }

    fun png(picture: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(picture, "png", it) }.toByteArray()

    fun jpeg(
        picture: BufferedImage,
        quality: Double = 0.85,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(out).use { stream ->
                writer.output = stream
                val param = writer.defaultWriteParam
                param.compressionMode = ImageWriteParam.MODE_EXPLICIT
                param.compressionQuality = quality.toFloat()
                writer.write(null, IIOImage(picture, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return out.toByteArray()
    }
}

/** The two things that are taken from the data of a camera. Everything else, the place above all, is never looked at. */
private class CameraData(
    val orientation: Int,
    val progressive: Boolean,
) {
    companion object {
        private const val PROGRESSIVE = 2

        fun of(bytes: ByteArray): CameraData =
            try {
                val data = ImageMetadataReader.readMetadata(ByteArrayInputStream(bytes), bytes.size.toLong())
                CameraData(
                    data
                        .getDirectoriesOfType(ExifIFD0Directory::class.java)
                        .firstNotNullOfOrNull { it.getInteger(ExifIFD0Directory.TAG_ORIENTATION) }
                        ?: 1,
                    data.getFirstDirectoryOfType(JpegDirectory::class.java)?.getInteger(JpegDirectory.TAG_COMPRESSION_TYPE) ==
                        PROGRESSIVE,
                )
            } catch (_: Exception) {
                // Damaged data about the picture is no reason to refuse the picture.
                CameraData(orientation = 1, progressive = true)
            }
    }
}
