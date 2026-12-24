package masroof.service.reading

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.InternalServerException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.DocumentBlockParam
import com.anthropic.models.messages.ImageBlockParam
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import kotlinx.coroutines.future.await
import masroof.core.receipt.AnswerCheck
import masroof.core.receipt.ReaderHints
import masroof.service.api.ReadingFallback
import masroof.service.files.FileType
import masroof.service.http.Limits
import masroof.service.reading.ClaudeReader.Outcome
import org.slf4j.LoggerFactory
import java.io.InterruptedIOException
import java.time.Duration
import java.util.Base64
import kotlin.time.Duration.Companion.days

/**
 * Asks Claude what stands on a receipt. Only the file, the day and the name of our company leave the server. The answer has a fixed form, and
 * [AnswerCheck] decides how much of it is sure: the rules are the same as for our own reader.
 *
 * Somebody is waiting in front of the screen, so there is one attempt and no second one: our own reader needs only a few seconds.
 */
class Claude(
    private val client: AnthropicClient,
    private val model: String,
    private val dailyReads: Int,
    private val limits: Limits,
) : ClaudeReader {
    private val log = LoggerFactory.getLogger(Claude::class.java)

    override suspend fun read(
        type: FileType,
        bytes: ByteArray,
        hints: ReaderHints,
    ): Outcome {
        // Every receipt costs a little, and in the demo anybody may send some.
        if (!limits.allows("claude", most = dailyReads, every = 1.days)) return Outcome.Fallback(ReadingFallback.daily_limit)
        return try {
            val message =
                client
                    .async()
                    .messages()
                    .create(question(type, bytes, hints))
                    .await()
            fieldsOf(message, hints)
        } catch (trouble: AnthropicException) {
            Outcome.Fallback(reasonOf(trouble))
        }
    }

    private fun question(
        type: FileType,
        bytes: ByteArray,
        hints: ReaderHints,
    ): MessageCreateParams {
        val data = Base64.getEncoder().encodeToString(bytes)
        val file =
            if (type == FileType.PDF) {
                ContentBlockParam.ofDocument(DocumentBlockParam.builder().base64Source(data).build())
            } else {
                val source = Base64ImageSource.builder().mediaType(Base64ImageSource.MediaType.of(type.mediaType)).data(data)
                ContentBlockParam.ofImage(ImageBlockParam.builder().source(source.build()).build())
            }
        val request = TextBlockParam.builder().text("Today is ${hints.today}. What is printed on this receipt?").build()
        val form = JsonOutputFormat.builder().schema(ClaudeAnswer.schema).build()
        return MessageCreateParams
            .builder()
            .model(model)
            .maxTokens(MOST_TOKENS)
            .system(ClaudeAnswer.instruction(hints.ownNames))
            // Copying what is printed needs little thought, and it has to be quick.
            .outputConfig(
                OutputConfig
                    .builder()
                    .effort(OutputConfig.Effort.LOW)
                    .format(form)
                    .build(),
            ).addUserMessageOfContentBlockParams(listOf(file, ContentBlockParam.ofText(request)))
            .build()
    }

    private fun fieldsOf(
        message: Message,
        hints: ReaderHints,
    ): Outcome {
        val stopped = message.stopReason().orElse(null)
        if (stopped == StopReason.REFUSAL) return Outcome.Fallback(ReadingFallback.refused)
        val text = message.content().mapNotNull { it.text().orElse(null)?.text() }.lastOrNull()
        val answer = if (stopped == StopReason.END_TURN && text != null) ClaudeAnswer.parse(text) else null
        if (answer == null) {
            log.warn("Claude gave no usable answer, it stopped with {}", stopped)
            return Outcome.Fallback(ReadingFallback.down)
        }
        return Outcome.Read(AnswerCheck(hints).check(answer))
    }

    private fun reasonOf(trouble: AnthropicException): ReadingFallback =
        when (trouble) {
            is AnthropicIoException -> {
                if (generateSequence<Throwable>(trouble) { it.cause }.any { it is InterruptedIOException }) {
                    ReadingFallback.slow
                } else {
                    log.warn("Claude cannot be reached: {}", trouble.cause?.javaClass?.simpleName)
                    ReadingFallback.down
                }
            }

            // Too many questions at once, or a failure over there: the next receipt may work again.
            is RateLimitException, is InternalServerException -> {
                log.warn("Claude is not available: status {}", trouble.statusCode())
                ReadingFallback.down
            }

            // A wrong key, no credit, a model that does not exist: somebody has to look at the settings.
            is AnthropicServiceException -> {
                log.error("Claude refuses our questions: status {}, {}", trouble.statusCode(), trouble.type().orElse(null))
                ReadingFallback.refused
            }

            else -> {
                log.warn("Claude gave an answer that cannot be read: {}", trouble.javaClass.simpleName)
                ReadingFallback.down
            }
        }

    override fun close() = client.close()

    companion object {
        /** Room for a long receipt and for the thoughts before it. */
        private const val MOST_TOKENS = 16_000L
        private val PATIENCE: Duration = Duration.ofSeconds(30)

        fun client(
            key: String,
            address: String? = null,
            patience: Duration = PATIENCE,
        ): AnthropicClient =
            AnthropicOkHttpClient
                .builder()
                .apiKey(key)
                .apply { address?.let(::baseUrl) }
                .timeout(patience)
                .maxRetries(0)
                .build()
    }
}
