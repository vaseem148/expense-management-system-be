package masroof.service.reading

import masroof.core.receipt.Word
import masroof.service.files.Grey
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.tesseract.ETEXT_DESC
import org.bytedeco.tesseract.TessBaseAPI
import org.bytedeco.tesseract.global.tesseract.OEM_LSTM_ONLY
import org.bytedeco.tesseract.global.tesseract.PSM_SINGLE_BLOCK
import org.bytedeco.tesseract.global.tesseract.RIL_WORD
import org.bytedeco.tesseract.global.tesseract.TessMonitorCreate
import org.bytedeco.tesseract.global.tesseract.TessMonitorDelete
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The recogniser cannot work on this machine, or it needed more time than it gets. */
class OcrFailed(
    message: String,
) : RuntimeException(message)

/**
 * Tesseract, inside of this process and without a network. The models stay in memory after the first picture (about 25 MB), and one picture
 * is read at a time.
 */
class Ocr(
    /** For one look at one picture: half a second on a laptop, but a free server has only a tenth of a processor. */
    private val patience: Duration = 60.seconds,
) : AutoCloseable {
    enum class Language(
        internal val model: String,
    ) {
        ENGLISH("eng"),
        ARABIC("ara"),
    }

    private val engines = mutableMapOf<Language, TessBaseAPI>()

    /**
     * The words of the picture with their places in it. One language at a time: with both together it often takes the Arabic model for a
     * number and loses digits.
     */
    @Synchronized
    fun words(
        picture: Grey,
        language: Language,
    ): List<Word> {
        val api = engines.getOrPut(language) { start(language) }
        api.SetPageSegMode(PSM_SINGLE_BLOCK)
        api.SetImage(picture.pixels, picture.width, picture.height, 1, picture.width)
        // It wants to know how large a printed inch is. A photo does not say it; this fits letters of 20 to 40 pixels.
        api.SetSourceResolution(DOTS_PER_INCH)
        val clock = TessMonitorCreate()
        try {
            clock.set_deadline_msecs(patience.inWholeMilliseconds.toInt())
            val code = api.Recognize(clock)
            if (code != 0 || ranOut(clock)) throw OcrFailed("the recogniser gave up after $patience")
            return collect(api)
        } finally {
            TessMonitorDelete(clock)
            api.Clear()
        }
    }

    private fun ranOut(clock: ETEXT_DESC): Boolean = clock.deadline_exceeded()

    private fun collect(api: TessBaseAPI): List<Word> {
        val words = mutableListOf<Word>()
        val place = api.GetIterator() ?: return words
        try {
            val left = IntPointer(1L)
            val top = IntPointer(1L)
            val right = IntPointer(1L)
            val bottom = IntPointer(1L)
            do {
                val text = place.GetUTF8Text(RIL_WORD) ?: continue
                val word = text.getString(Charsets.UTF_8).trim()
                text.deallocate()
                if (word.isEmpty() || !place.BoundingBox(RIL_WORD, left, top, right, bottom)) continue
                words += Word(word, left.get(), top.get(), right.get(), bottom.get(), place.Confidence(RIL_WORD).toInt())
            } while (place.Next(RIL_WORD))
            listOf(left, top, right, bottom).forEach(IntPointer::close)
        } finally {
            place.close()
        }
        return words
    }

    private fun start(language: Language): TessBaseAPI {
        val api = TessBaseAPI()
        if (api.Init(models.toString(), language.model, OEM_LSTM_ONLY) != 0) {
            api.close()
            throw OcrFailed("the models of the recogniser cannot be loaded from $models")
        }
        return api
    }

    @Synchronized
    override fun close() {
        for (engine in engines.values) {
            engine.End()
            engine.close()
        }
        engines.clear()
    }

    private companion object {
        const val DOTS_PER_INCH = 200

        /** Tesseract opens files, not resources, so the models are laid into a folder of this process. */
        val models: Path by lazy {
            // Without this JavaCPP unpacks the libraries into the home folder, which a container does not always have.
            if (System.getProperty(LIBRARIES) == null) {
                System.setProperty(LIBRARIES, Path.of(System.getProperty("java.io.tmpdir"), "masroof-libraries").toString())
            }
            val folder = Files.createTempDirectory("masroof-models")
            // Java deletes in the opposite order: the folder, when it is empty.
            folder.toFile().deleteOnExit()
            for (name in listOf("eng.traineddata", "ara.traineddata")) {
                val file = folder.resolve(name)
                Ocr::class.java.getResourceAsStream("/tessdata/$name")!!.use { Files.copy(it, file) }
                file.toFile().deleteOnExit()
            }
            folder
        }
        const val LIBRARIES = "org.bytedeco.javacpp.cachedir"
    }
}
