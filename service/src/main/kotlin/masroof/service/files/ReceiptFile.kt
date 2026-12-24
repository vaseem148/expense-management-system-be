package masroof.service.files

import masroof.core.expense.PictureHash
import java.awt.image.BufferedImage
import java.security.MessageDigest

/** A file that was sent, made ready to be kept. A picture is kept as [large] only, a PDF as it came and with pictures of its first page. */
class ReceiptFile(
    val type: FileType,
    val pages: Int,
    val width: Int,
    val height: Int,
    /** Of the bytes that were sent. */
    val sha256: ByteArray,
    /** Only of pictures: PDFs of the same supplier look alike to the last line. */
    val pictureHash: PictureHash?,
    val pdf: ByteArray?,
    val large: ByteArray,
    val small: ByteArray,
) {
    companion object {
        const val MOST_BYTES = 10 * 1024 * 1024

        /** Looks at what somebody sent and refuses it with a [RefusedFile], or makes it ready. Takes up to 100 MB: one at a time. */
        fun of(bytes: ByteArray): ReceiptFile {
            if (bytes.size > MOST_BYTES) throw RefusedFile(RefusedFile.Code.too_large, MOST_BYTES.toLong())
            return when (val type = FileType.of(bytes) ?: throw RefusedFile(RefusedFile.Code.wrong_media)) {
                FileType.PDF -> PdfFile.open(bytes).use { ready(bytes, type, it.pages, it.picture(0)) }
                FileType.JPEG, FileType.PNG -> ready(bytes, type, 1, Pictures.open(bytes, type))
            }
        }

        private fun ready(
            bytes: ByteArray,
            type: FileType,
            pages: Int,
            picture: BufferedImage,
        ) = ReceiptFile(
            // Pictures are written anew as JPEG, and with that everything is gone that a camera adds to them.
            type = if (type == FileType.PDF) FileType.PDF else FileType.JPEG,
            pages = pages,
            width = picture.width,
            height = picture.height,
            sha256 = MessageDigest.getInstance("SHA-256").digest(bytes),
            pictureHash = if (type == FileType.PDF) null else Grey.of(picture).hash(),
            pdf = bytes.takeIf { type == FileType.PDF },
            large = Pictures.jpeg(picture),
            small = Pictures.jpeg(Pictures.resize(picture, Pictures.SMALL_WIDTH), quality = 0.8),
        )
    }
}
