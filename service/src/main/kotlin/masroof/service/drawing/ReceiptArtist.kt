package masroof.service.drawing

import kotlinx.datetime.LocalTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import masroof.core.receipt.Paper
import masroof.core.receipt.PrintedReceipt
import masroof.service.files.FileType
import masroof.service.files.Pictures
import java.awt.image.BufferedImage
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * Draws receipts that never existed: the samples, and the receipts of the demo company, which are kept as data and drawn when somebody looks.
 * The same data is always the same picture.
 */
object ReceiptArtist {
    /** Of every photo and of every page, so that nothing has to be drawn to know it. */
    const val WIDTH = 1080
    private const val PHOTO_HEIGHT = 1800

    fun heightOf(paper: Paper): Int =
        when (paper) {
            Paper.strip -> PHOTO_HEIGHT
            Paper.page -> (WIDTH * PageSheet.HEIGHT / PageSheet.WIDTH).roundToInt()
        }

    /** A strip lies on a desk and somebody photographs it; a page comes from a computer and is flat. */
    fun picture(
        receipt: PrintedReceipt,
        width: Int = WIDTH,
        shot: Shot = handHeld(receipt),
    ): BufferedImage {
        val sheet = sheetOf(receipt)
        val height = (heightOf(receipt.paper).toDouble() * width / WIDTH).roundToInt()
        if (receipt.paper == Paper.page) return SheetPainter.picture(sheet, width / sheet.width)
        val scale = min(width * PAPER_SHARE / sheet.width, height * PAPER_SHARE_HIGH / sheet.height)
        return shot.of(SheetPainter.picture(sheet, scale), width, height, torn = true)
    }

    fun draw(
        receipt: PrintedReceipt,
        type: FileType,
        width: Int = WIDTH,
    ): ByteArray =
        when (type) {
            FileType.JPEG -> Pictures.jpeg(picture(receipt, width), quality = 0.82)
            FileType.PNG -> Pictures.png(SheetPainter.picture(sheetOf(receipt), width / sheetOf(receipt).width))
            FileType.PDF -> pdf(receipt)
        }

    private fun pdf(receipt: PrintedReceipt): ByteArray {
        val made = receipt.day.atTime(receipt.time ?: LocalTime(12, 0)).toInstant(UtcOffset(hours = 4))
        return SheetPainter.pdf(sheetOf(receipt), "${receipt.merchant.name} ${receipt.number.orEmpty()}".trim(), made)
    }

    internal fun sheetOf(receipt: PrintedReceipt): Sheet =
        when (receipt.paper) {
            Paper.strip -> StripSheet(receipt).sheet()
            Paper.page -> PageSheet(receipt).sheet()
        }

    /** Nobody holds a phone quite straight. */
    private fun handHeld(receipt: PrintedReceipt): Shot {
        // Not the hash of the whole receipt: that of an enum is another one in every process.
        val seed = with(receipt) { "${merchant.name} $number $day $time $total" }.hashCode()
        val random = Random(seed)
        return Shot(
            seed = seed,
            tilt = random.nextDouble(-2.2, 2.2),
            lean = random.nextDouble(-0.03, 0.05),
            light = random.nextDouble(0.04, 0.16),
            blur = 0.35,
            noise = 2.5,
        )
    }

    private const val PAPER_SHARE = 0.78
    private const val PAPER_SHARE_HIGH = 0.94
}
