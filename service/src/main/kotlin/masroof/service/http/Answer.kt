package masroof.service.http

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import masroof.service.AppJson
import kotlin.time.Duration

/** What an operation answers. JSON is written at once, so that the same text can be stored for a repeated request. */
sealed interface Answer {
    data class Json(
        val status: HttpStatusCode,
        val text: String,
    ) : Answer

    data object Empty : Answer

    /** A picture, a PDF or a CSV. With a [name] the browser saves it instead of showing it. */
    class File(
        val bytes: ByteArray,
        val type: ContentType,
        val name: String? = null,
        /** How long a browser may keep it without asking again. Only for what can never change. */
        val keepFor: Duration? = null,
    ) : Answer
}

inline fun <reified T> ok(value: T): Answer = Answer.Json(HttpStatusCode.OK, AppJson.encodeToString(value))

inline fun <reified T> created(value: T): Answer = Answer.Json(HttpStatusCode.Created, AppJson.encodeToString(value))

inline fun <reified T> accepted(value: T): Answer = Answer.Json(HttpStatusCode.Accepted, AppJson.encodeToString(value))

fun nothing(): Answer = Answer.Empty
