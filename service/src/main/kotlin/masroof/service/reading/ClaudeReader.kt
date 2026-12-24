package masroof.service.reading

import masroof.core.receipt.ReaderHints
import masroof.core.receipt.ReceiptFields
import masroof.service.api.ReadingFallback
import masroof.service.files.FileType

/** Lets Claude read a receipt. Whatever goes wrong is an [Outcome.Fallback], never an error: then our own reader does it. */
interface ClaudeReader : AutoCloseable {
    suspend fun read(
        type: FileType,
        bytes: ByteArray,
        hints: ReaderHints,
    ): Outcome

    override fun close() = Unit

    sealed interface Outcome {
        class Read(
            val fields: ReceiptFields,
        ) : Outcome

        class Fallback(
            val why: ReadingFallback,
        ) : Outcome
    }
}
