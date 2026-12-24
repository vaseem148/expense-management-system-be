package masroof.service.http

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** An empty strip of paper, sent as a picture for operations that nobody has written yet. */
internal object ExamplePicture {
    private const val WIDTH = 300
    private const val HEIGHT = 500
    private const val MARGIN = 30
    private const val LINE = 30

    val jpeg: ByteArray by lazy {
        val image = BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB)
        val pen = image.createGraphics()
        pen.color = Color(0xFB, 0xF9, 0xF4)
        pen.fillRect(0, 0, WIDTH, HEIGHT)
        pen.color = Color(0xD8, 0xD3, 0xC6)
        for (y in MARGIN until HEIGHT - MARGIN step LINE) pen.fillRect(MARGIN, y, WIDTH - 2 * MARGIN, 6)
        pen.dispose()
        ByteArrayOutputStream().also { ImageIO.write(image, "jpeg", it) }.toByteArray()
    }
}
