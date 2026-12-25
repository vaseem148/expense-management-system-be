package masroof.service.http

import io.ktor.http.CacheControl
import io.ktor.http.ContentDisposition
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.auth.HttpAuthHeader
import io.ktor.http.content.TextContent
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.auth.parseAuthorizationHeader
import io.ktor.server.plugins.callid.CallId
import io.ktor.server.plugins.callid.callId
import io.ktor.server.plugins.callid.callIdMdc
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.calllogging.processingTimeMillis
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.gzip
import io.ktor.server.plugins.compression.matchContentType
import io.ktor.server.plugins.compression.minimumSize
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.contentLength
import io.ktor.server.request.contentType
import io.ktor.server.request.header
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.uri
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.route
import io.ktor.util.AttributeKey
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.io.readByteArray
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import masroof.service.AppJson
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.contract.Access
import masroof.service.contract.Operation
import masroof.service.session.Caller
import masroof.service.session.Sessions
import org.slf4j.event.Level
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.sql.SQLException
import java.util.Base64
import kotlin.uuid.Uuid

/** What every answer needs, whoever gives it: a number for the log, compression, and problems in the form of the contract. */
fun Application.installAnswers() {
    install(CallId) {
        header(HttpHeaders.XRequestId)
        generate { Uuid.random().toString() }
        verify { id -> REQUEST_ID.matches(id) }
    }
    install(CallLogging) {
        level = Level.INFO
        callIdMdc("request")
        filter { call -> call.request.path().startsWith("/api/") && call.request.path() != "/api/health" }
        // Without the query: people search for names, and those do not belong in a log.
        format { call ->
            val status = call.response.status()?.value ?: "-"
            "${call.request.httpMethod.value} ${call.request.path()} $status ${call.processingTimeMillis()} ms"
        }
    }
    install(Compression) {
        gzip {
            minimumSize(SMALLEST_COMPRESSED)
            matchContentType(ContentType.Application.Json, ContentType.Text.Any, ContentType.parse("application/yaml"))
        }
    }
    install(StatusPages) {
        exception<ProblemException> { call, problem -> call.send(problem) }
        exception<Throwable> { call, cause ->
            if (cause is CancellationException) throw cause
            val code = if (cause.isDatabaseDown()) ProblemCode.database_down else ProblemCode.internal
            call.application.log.error("${call.request.httpMethod.value} ${call.request.path()} failed: $code", cause)
            call.send(ProblemException(code))
        }
        // An address that the contract does not know. A problem of our own passes here too and stays as it is.
        status(HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed) { call, _ ->
            val isOurs = PROBLEM_SENT in call.attributes
            if (!isOurs && call.request.path().startsWith("/api")) call.send(ProblemException(ProblemCode.not_found))
        }
    }
}

/** What the operations need from the rest of the program. */
class Ground(
    val sessions: Sessions,
    val idempotency: Idempotency,
    val known: KnownAnswers,
    val rush: Rush,
    val trustedProxies: Int,
)

/** Every operation of the contract gets its address here; there is no other list of routes. */
fun Route.serve(
    operations: Operations,
    ground: Ground,
) {
    for (operation in operations.all) {
        val handler = operations[operation]
        route(operation.path, operation.method) {
            handle {
                val request = call.checked(operation, ground)
                when {
                    handler == null -> {
                        call.sendExample(operation)
                    }

                    operation.method == HttpMethod.Get && operation.access is Access.SignedIn -> {
                        call.respondIfNew(request, ground.known, handler)
                    }

                    else -> {
                        call.send(request.handler())
                    }
                }
            }
        }
    }
}

private suspend fun RoutingCall.checked(
    operation: Operation,
    ground: Ground,
): Request {
    val address = clientAddress(ground.trustedProxies)
    ground.rush.count("address $address", Rush.REQUESTS_OF_AN_ADDRESS)
    val caller = callerOf(operation, ground.sessions)
    if (caller != null) {
        ground.rush.count("person ${caller.id}", Rush.REQUESTS_OF_A_PERSON)
        if (operation.method != HttpMethod.Get) ground.rush.count("changes ${caller.id}", Rush.CHANGES_OF_A_PERSON)
    }
    val inPath = pathParameters.entries().associate { (name, values) -> name to values.first() }
    val query = request.queryParameters.entries()
    val problems =
        operation.checkPath(inPath) +
            operation.checkQuery(query.associate { (name, values) -> name to values.first() }) +
            query.filter { it.value.size > 1 }.map { FieldProblem(it.key, FieldProblemCode.too_many, 1) }
    if (problems.isNotEmpty()) invalid(problems)
    if (operation.needsKey) Request.checkKey(this)
    val content = if (operation.takesJson) readJsonBytes() else ByteArray(0)
    val json =
        if (operation.takesJson) {
            parsed(content).also { value ->
                operation.checkBody(value).ifNotEmpty(::invalid)
            }
        } else {
            null
        }
    return Request(
        call = this,
        operation = operation,
        address = address,
        signedIn = caller,
        inPath = inPath,
        inQuery = query.associate { (name, values) -> name to values.first() },
        json = json,
        content = content,
        idempotency = ground.idempotency,
    )
}

private fun List<FieldProblem>.ifNotEmpty(then: (List<FieldProblem>) -> Unit) {
    if (isNotEmpty()) then(this)
}

private suspend fun RoutingCall.callerOf(
    operation: Operation,
    sessions: Sessions,
): Caller? =
    when (val access = operation.access) {
        Access.Everybody -> {
            null
        }

        is Access.SignedIn -> {
            val header = runCatching { request.parseAuthorizationHeader() }.getOrNull() as? HttpAuthHeader.Single
            val token = header?.takeIf { it.authScheme.equals("Bearer", ignoreCase = true) }?.blob
            sessions.caller(token).also { if (it.role !in access.roles) refuse(ProblemCode.forbidden) }
        }
    }

private suspend fun ApplicationCall.readJsonBytes(): ByteArray {
    if (!request.contentType().match(ContentType.Application.Json)) refuse(ProblemCode.wrong_media)
    val tooLarge = ProblemDetails(limit = LARGEST_JSON)
    if ((request.contentLength() ?: 0) > LARGEST_JSON) refuse(ProblemCode.too_large, tooLarge)
    val bytes = receiveChannel().readBuffer(LARGEST_JSON + 1).readByteArray()
    if (bytes.size > LARGEST_JSON) refuse(ProblemCode.too_large, tooLarge)
    return bytes
}

private fun parsed(bytes: ByteArray): JsonElement =
    try {
        val text =
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        AppJson.parseToJsonElement(text)
    } catch (_: CharacterCodingException) {
        refuse(ProblemCode.bad_request)
    } catch (_: SerializationException) {
        refuse(ProblemCode.bad_request)
    }

/** The same question again, and nothing has been written since the answer: then nobody works it out a second time. */
private suspend fun RoutingCall.respondIfNew(
    asked: Request,
    known: KnownAnswers,
    handler: Handler,
) {
    val address = request.uri
    known.stillGood(asked.caller, address, tagsOfClient())?.let { tag ->
        response.header(HttpHeaders.ETag, tag)
        response.header(HttpHeaders.CacheControl, ASK_AGAIN)
        return respond(HttpStatusCode.NotModified)
    }
    send(asked.handler())
    // What a browser may keep without asking is asked for once; to remember it here is of no use.
    val sent = response.headers[HttpHeaders.ETag]
    if (sent != null && response.headers[HttpHeaders.CacheControl] == ASK_AGAIN) known.keep(asked.caller, address, sent)
}

private suspend fun ApplicationCall.send(answer: Answer) {
    when (answer) {
        is Answer.Empty -> {
            respond(HttpStatusCode.NoContent)
        }

        is Answer.Json -> {
            val bytes = answer.text.encodeToByteArray()
            if (request.httpMethod == HttpMethod.Get && answer.status == HttpStatusCode.OK) {
                if (isKnown(bytes, ASK_AGAIN)) return respond(HttpStatusCode.NotModified)
            } else {
                response.header(HttpHeaders.CacheControl, "no-store")
            }
            respondBytes(bytes, ContentType.Application.Json, answer.status)
        }

        is Answer.File -> {
            val kept = answer.keepFor?.let { "private, max-age=${it.inWholeSeconds}, immutable" } ?: ASK_AGAIN
            if (isKnown(answer.bytes, kept)) return respond(HttpStatusCode.NotModified)
            answer.name?.let { name ->
                val disposition = ContentDisposition.Attachment.withParameter(ContentDisposition.Parameters.FileName, name)
                response.header(HttpHeaders.ContentDisposition, disposition.toString())
            }
            // A file somebody has sent is never run as a page.
            response.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
            response.header("X-Content-Type-Options", "nosniff")
            respondBytes(answer.bytes, answer.type)
        }
    }
}

/** Says with an ETag what this answer is, and whether the client has it already: then nothing is sent again. */
private fun ApplicationCall.isKnown(
    bytes: ByteArray,
    caching: String,
): Boolean {
    val hash = MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(TAG_BYTES)
    val tag = "W/\"${Base64.getUrlEncoder().withoutPadding().encodeToString(hash)}\""
    response.header(HttpHeaders.ETag, tag)
    response.header(HttpHeaders.CacheControl, caching)
    return tag in tagsOfClient()
}

private fun ApplicationCall.tagsOfClient(): List<String> =
    request
        .header(HttpHeaders.IfNoneMatch)
        .orEmpty()
        .split(",")
        .map(String::trim)
        .filter(String::isNotEmpty)

private suspend fun ApplicationCall.send(problem: ProblemException) {
    attributes.put(PROBLEM_SENT, Unit)
    problem.details?.seconds?.let { response.header(HttpHeaders.RetryAfter, it.toString()) }
    response.header(HttpHeaders.CacheControl, CacheControl.NoStore(null).toString())
    respond(
        TextContent(
            text = AppJson.encodeToString(problem.toProblem(callId)),
            contentType = ContentType.Application.ProblemJson,
            status = problem.code.status,
        ),
    )
}

/** The answer of the contract's first example, for operations that nobody has written yet. */
private suspend fun ApplicationCall.sendExample(operation: Operation) {
    response.header("X-Preview", "example")
    val success = operation.success
    val type = success.type
    when {
        type == null -> send(Answer.Empty)
        type.match(ContentType.Application.Json) -> send(Answer.Json(success.status, success.example.toString()))
        type.match(ContentType.Image.Any) -> send(Answer.File(ExamplePicture.jpeg, ContentType.Image.JPEG))
        else -> send(Answer.File("\uFEFFexample\r\n".encodeToByteArray(), type, "example.csv"))
    }
}

/**
 * The address of the client. Behind proxies it is what the outermost proxy that we trust has written; everything further left in the
 * header was sent by the client, who may write there what they like.
 */
private fun ApplicationCall.clientAddress(trustedProxies: Int): String {
    val direct = request.local.remoteAddress
    if (trustedProxies == 0) return direct
    val chain =
        request.headers
            .getAll(HttpHeaders.XForwardedFor)
            .orEmpty()
            .flatMap { it.split(",") }
            .map(String::trim)
            .filter(String::isNotEmpty)
    return (chain.getOrNull(chain.size - trustedProxies) ?: direct).take(LONGEST_ADDRESS)
}

private fun Throwable.isDatabaseDown(): Boolean =
    generateSequence(this, Throwable::cause)
        .take(CAUSES)
        .filterIsInstance<SQLException>()
        .any {
            it is java.sql.SQLTransientConnectionException || it.sqlState.orEmpty().startsWith("08") ||
                it.sqlState.orEmpty().startsWith("57P")
        }

private val PROBLEM_SENT = AttributeKey<Unit>("problem sent")
private val REQUEST_ID = Regex("[A-Za-z0-9._-]{8,60}")
private const val LARGEST_JSON = 262_144L
private const val SMALLEST_COMPRESSED = 1_024L
private const val LONGEST_ADDRESS = 60
private const val TAG_BYTES = 12
private const val ASK_AGAIN = "private, no-cache"
private const val CAUSES = 10
