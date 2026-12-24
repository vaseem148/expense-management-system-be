package masroof.service.receipt

import io.ktor.http.ContentType
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveMultipart
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.files.ReceiptFile
import masroof.service.http.invalid
import masroof.service.http.refuse
import java.io.IOException
import java.security.MessageDigest
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The form in which a file arrives: `id`, `capturedAt` and `file`, each exactly once. */
internal class Upload(
    val id: Uuid,
    val capturedAt: Instant,
    val file: ByteArray,
) {
    /** What makes it the same request when the Idempotency-Key comes a second time. The border between the parts is another one then. */
    fun fingerprint(): ByteArray =
        MessageDigest
            .getInstance("SHA-256")
            .apply {
                update("$id $capturedAt".encodeToByteArray())
            }.digest(file)

    companion object {
        private const val FIELD_LENGTH = 200

        /** The names and borders around the file. */
        private const val WRAPPING = 4_096

        /** Reads the form, and never more of it than a receipt may have. */
        suspend fun of(call: ApplicationCall): Upload {
            if (!call.request.contentType().match(ContentType.MultiPart.FormData)) refuse(ProblemCode.wrong_media)
            if ((call.request.contentLength() ?: 0) > ReceiptFile.MOST_BYTES + WRAPPING) tooLarge()
            val fields = mutableMapOf<String, String>()
            var file: ByteArray? = null
            val problems = mutableListOf<FieldProblem>()
            try {
                call.receiveMultipart(formFieldLimit = ReceiptFile.MOST_BYTES + WRAPPING.toLong()).forEachPart { part ->
                    val name = part.name.orEmpty()
                    when {
                        name == "file" && part is PartData.FileItem -> {
                            val bytes = part.provider().readBuffer(ReceiptFile.MOST_BYTES + 1L).readByteArray()
                            if (bytes.size > ReceiptFile.MOST_BYTES) tooLarge()
                            if (file != null) problems += FieldProblem(name, FieldProblemCode.too_many, 1)
                            file = bytes
                        }

                        name in listOf("id", "capturedAt") && part is PartData.FormItem -> {
                            if (part.value.length >
                                FIELD_LENGTH
                            ) {
                                problems += FieldProblem(name, FieldProblemCode.too_long, FIELD_LENGTH.toLong())
                            }
                            if (fields.put(name, part.value) != null) problems += FieldProblem(name, FieldProblemCode.too_many, 1)
                        }

                        else -> {
                            val known = name in listOf("id", "capturedAt", "file")
                            problems +=
                                FieldProblem(name.take(60), if (known) FieldProblemCode.wrong_type else FieldProblemCode.unknown)
                        }
                    }
                    part.release()
                }
            } catch (_: IOException) {
                // The form is cut off or is none.
                refuse(ProblemCode.bad_request)
            }
            val id = fields["id"]?.let { text -> runCatching { Uuid.parse(text) }.getOrNull() }
            val moment = fields["capturedAt"]?.let { text -> runCatching { Instant.parse(text) }.getOrNull() }
            if (id == null) problems += problemWith("id", fields)
            if (moment == null) problems += problemWith("capturedAt", fields)
            if (file == null) problems += FieldProblem("file", FieldProblemCode.required)
            if (problems.isNotEmpty()) invalid(problems.distinctBy(FieldProblem::field))
            return Upload(id!!, moment!!, file!!)
        }

        private fun problemWith(
            name: String,
            fields: Map<String, String>,
        ) = FieldProblem(name, if (name in fields) FieldProblemCode.format else FieldProblemCode.required)

        private fun tooLarge(): Nothing = refuse(ProblemCode.too_large, ProblemDetails(limit = ReceiptFile.MOST_BYTES.toLong()))
    }
}
