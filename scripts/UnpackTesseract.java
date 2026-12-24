import org.bytedeco.javacpp.Loader;
import org.bytedeco.tesseract.TessBaseAPI;
import org.bytedeco.tesseract.global.tesseract;

/**
 * Unpacks the program that reads receipts out of its library, into -Dorg.bytedeco.javacpp.cachedir. The Dockerfile does it once, so that no
 * server has to when it starts, and an image on which it does not run is not finished at all.
 */
void main() {
    Loader.load(tesseract.class);
    IO.println("Tesseract " + TessBaseAPI.Version().getString() + " is unpacked and runs");
}
