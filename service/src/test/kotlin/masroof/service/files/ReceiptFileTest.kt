package masroof.service.files

import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.GpsDirectory
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.random.Random

class ReceiptFileTest :
    StringSpec({
        fun refused(bytes: ByteArray) = shouldThrow<RefusedFile> { ReceiptFile.of(bytes) }

        "the first bytes say what a file is, not its name" {
            FileType.of(Pictures.jpeg(corners(80, 60))) shouldBe FileType.JPEG
            FileType.of(Pictures.png(corners(80, 60))) shouldBe FileType.PNG
            FileType.of(pdf(pages = 1)) shouldBe FileType.PDF
            for (other in listOf(
                "GIF89a....",
                "<svg xmlns='http://www.w3.org/2000/svg'/>",
                "\u0000\u0000\u0000\u0018ftypheic",
                "PK34",
                "",
            )) {
                refused(other.toByteArray(Charsets.ISO_8859_1)).code shouldBe RefusedFile.Code.wrong_media
            }
        }

        "ten megabytes are taken, one byte more is not" {
            val picture = Pictures.jpeg(corners(80, 60))
            ReceiptFile.of(picture.copyOf(ReceiptFile.MOST_BYTES)).width shouldBe 80
            val refusal = refused(picture.copyOf(ReceiptFile.MOST_BYTES + 1))
            refusal.code shouldBe RefusedFile.Code.too_large
            refusal.limit shouldBe 10_485_760
        }

        "damaged files are refused, wherever they are damaged" {
            val noisy = noise(900, 1200)
            for (bytes in listOf(Pictures.jpeg(noisy), Pictures.png(noisy), pdf(pages = 1))) {
                refused(bytes.copyOf(bytes.size / 2)).code shouldBe RefusedFile.Code.unreadable_file
                refused(bytes.copyOf(12)).code shouldBe RefusedFile.Code.unreadable_file
            }
        }

        "a picture of absurd size is refused before it is decoded" {
            // 40,000 x 40,000 white pixels fit into two megabytes and would need five gigabytes.
            val header =
                ByteBuffer
                    .allocate(13)
                    .putInt(40_000)
                    .putInt(40_000)
                    .put(byteArrayOf(8, 2, 0, 0, 0))
                    .array()
            val bytes = PNG_START + chunk("IHDR", header) + chunk("IDAT", ByteArray(100)) + chunk("IEND", ByteArray(0))
            refused(bytes).code shouldBe RefusedFile.Code.unreadable_file
        }

        "a picture is turned upright, whichever way the camera was held" {
            val upright = corners(640, 960)
            for (orientation in 1..8) {
                val file = ReceiptFile.of(withCameraData(Pictures.jpeg(asHeld(upright, orientation), 0.95), orientation))
                val picture = Pictures.open(file.large, FileType.JPEG)
                withClue("orientation $orientation") {
                    picture.width shouldBe 640
                    picture.height shouldBe 960
                    // Red in the upper left corner, blue in the upper right one, the rest is white.
                    Color(picture.getRGB(40, 40)).run { red - blue } shouldBeGreaterThan 100
                    Color(picture.getRGB(600, 40)).run { blue - red } shouldBeGreaterThan 100
                    Color(picture.getRGB(40, 920)).run { abs(red - blue) } shouldBeLessThan 30
                }
            }
        }

        "the place where a photo was taken is not kept" {
            val sent = withCameraData(Pictures.jpeg(corners(300, 200)), orientation = 1)
            ImageMetadataReader
                .readMetadata(sent.inputStream())
                .getFirstDirectoryOfType(GpsDirectory::class.java)
                .geoLocation
                .shouldNotBeNull()

            val file = ReceiptFile.of(sent)

            for (kept in listOf(file.large, file.small)) {
                ImageMetadataReader
                    .readMetadata(kept.inputStream())
                    .directories
                    .map { it.name }
                    .filter { "Exif" in it || "GPS" in it || "XMP" in it || "ICC" in it }
                    .shouldBeEmpty()
            }
        }

        "a large photo is made smaller, a small one stays as it is" {
            val photo = ReceiptFile.of(Pictures.jpeg(corners(3024, 4032)))
            photo.width shouldBe 1600
            photo.height shouldBe 2133
            ImageIO.read(photo.small.inputStream()).width shouldBe 480

            val little = ReceiptFile.of(Pictures.png(corners(300, 500)))
            little.width shouldBe 300
            little.type shouldBe FileType.JPEG
            ImageIO.read(little.small.inputStream()).width shouldBe 300

            // A strip of two metres keeps its proportions and does not become ten thousand pixels high.
            val strip = ReceiptFile.of(Pictures.jpeg(corners(1500, 9000)))
            strip.width shouldBe 1000
            strip.height shouldBe 6000
        }

        "what is transparent becomes white" {
            val image = BufferedImage(200, 200, BufferedImage.TYPE_INT_ARGB)
            Color(ImageIO.read(ReceiptFile.of(Pictures.png(image)).large.inputStream()).getRGB(100, 100)).red shouldBeGreaterThan
                250
        }

        "a PDF is kept as it came, with a picture of its first page" {
            val sent = pdf(pages = 5)
            val file = ReceiptFile.of(sent)
            file.pdf!! contentEquals sent shouldBe true
            file.pages shouldBe 5
            file.width shouldBe 1600
            file.pictureHash shouldBe null
        }

        "a PDF with too many pages or a password is refused" {
            val refusal = refused(pdf(pages = 6))
            refusal.code shouldBe RefusedFile.Code.unreadable_file
            refusal.limit shouldBe 5

            refused(pdf(pages = 1, password = "secret")).run {
                code shouldBe RefusedFile.Code.unreadable_file
                limit shouldBe null
            }
            // Protected against changes only: everybody can open it, so it can be read here too.
            ReceiptFile.of(pdf(pages = 1, password = "", owner = "secret")).pages shouldBe 1
        }

        "a small PDF that unpacks into gigabytes is refused before that" {
            val zeros = ByteArray(1024 * 1024)
            val packed = ByteArrayOutputStream()
            DeflaterOutputStream(packed).use { out -> repeat(100) { out.write(zeros) } }
            val bomb =
                "%PDF-1.7\n1 0 obj\n<</Length ${packed.size()}/Filter/FlateDecode>>\nstream\n".toByteArray() +
                    packed.toByteArray() + "\nendstream\nendobj\n%%EOF".toByteArray()
            PackedStreams.tooLarge(bomb) shouldBe true
            refused(bomb).code shouldBe RefusedFile.Code.unreadable_file

            // Packed twice, the first layer is small.
            val twice = ByteArrayOutputStream()
            DeflaterOutputStream(twice).use { it.write(packed.toByteArray()) }
            PackedStreams.tooLarge("stream\r\n".toByteArray() + twice.toByteArray()) shouldBe true
            PackedStreams.tooLarge(pdf(pages = 5)) shouldBe false
        }
    })

private val PNG_START = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

private fun chunk(
    name: String,
    data: ByteArray,
): ByteArray {
    val body = name.toByteArray() + data
    val sum = CRC32().apply { update(body) }.value.toInt()
    return ByteBuffer
        .allocate(12 + data.size)
        .putInt(data.size)
        .put(body)
        .putInt(sum)
        .array()
}

/** White, with a red square in the upper left corner and a blue one in the upper right. */
private fun corners(
    width: Int,
    height: Int,
): BufferedImage {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    val graphics = image.createGraphics()
    graphics.color = Color.WHITE
    graphics.fillRect(0, 0, width, height)
    val side = minOf(width, height) / 5
    graphics.color = Color.RED
    graphics.fillRect(0, 0, side, side)
    graphics.color = Color.BLUE
    graphics.fillRect(width - side, 0, side, side)
    graphics.dispose()
    return image
}

private fun noise(
    width: Int,
    height: Int,
): BufferedImage {
    val random = Random(1)
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until height) for (x in 0 until width) image.setRGB(x, y, random.nextInt(0xFFFFFF))
    return image
}

/** What the sensor sees when the camera is held in this way: the opposite of what makes the picture upright again. */
private fun asHeld(
    upright: BufferedImage,
    orientation: Int,
): BufferedImage {
    val sideways = orientation > 4
    val width = if (sideways) upright.height else upright.width
    val height = if (sideways) upright.width else upright.height
    val held = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    for (y in 0 until height) {
        for (x in 0 until width) {
            val (fromX, fromY) =
                when (orientation) {
                    1 -> x to y
                    2 -> width - 1 - x to y
                    3 -> width - 1 - x to height - 1 - y
                    4 -> x to height - 1 - y
                    5 -> y to x
                    6 -> height - 1 - y to x
                    7 -> height - 1 - y to width - 1 - x
                    else -> y to width - 1 - x
                }
            held.setRGB(x, y, upright.getRGB(fromX, fromY))
        }
    }
    return held
}

/** Puts the way the camera was held, and a place in Dubai, into a JPEG, as a phone does. */
private fun withCameraData(
    jpeg: ByteArray,
    orientation: Int,
): ByteArray {
    val data = ByteBuffer.allocate(200).order(ByteOrder.LITTLE_ENDIAN)
    // The picture: two fields, the second one says where the place begins (at 38, counted from "II").
    data.put("II*\u0000".toByteArray()).putInt(8)
    data.putShort(2)
    data
        .putShort(0x0112)
        .putShort(3)
        .putInt(1)
        .putInt(orientation)
    data
        .putShort(0x8825.toShort())
        .putShort(4)
        .putInt(1)
        .putInt(38)
    data.putInt(0)
    // The place: north, 25 12 0, east, 55 16 0; the numbers stand behind the fields (at 92 and 116).
    data.putShort(4)
    data
        .putShort(1)
        .putShort(2)
        .putInt(2)
        .putInt('N'.code)
    data
        .putShort(2)
        .putShort(5)
        .putInt(3)
        .putInt(92)
    data
        .putShort(3)
        .putShort(2)
        .putInt(2)
        .putInt('E'.code)
    data
        .putShort(4)
        .putShort(5)
        .putInt(3)
        .putInt(116)
    data.putInt(0)
    for (number in listOf(25, 12, 0, 55, 16, 0)) data.putInt(number).putInt(1)
    val body = "Exif\u0000\u0000".toByteArray() + data.array().copyOf(data.position())
    val length = body.size + 2
    val head = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte())
    return jpeg.copyOf(2) + head + body + jpeg.copyOfRange(2, jpeg.size)
}

private fun pdf(
    pages: Int,
    password: String? = null,
    owner: String = "owner",
): ByteArray {
    val out = ByteArrayOutputStream()
    PDDocument().use { document ->
        repeat(pages) { document.addPage(PDPage()) }
        if (password != null) {
            document.protect(StandardProtectionPolicy(owner, password, AccessPermission().apply { setCanModify(false) }))
        }
        document.save(out)
    }
    return out.toByteArray()
}
