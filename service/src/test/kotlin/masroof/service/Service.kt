package masroof.service

import io.kotest.matchers.collections.shouldBeEmpty
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.JsonObject
import masroof.core.expense.Role
import masroof.service.api.Client
import masroof.service.api.DemoSignIn
import masroof.service.api.Me
import masroof.service.api.Problem
import masroof.service.api.Session
import masroof.service.contract.Contract
import masroof.service.db.PersonTable
import masroof.service.db.Store
import masroof.service.jobs.Jobs
import masroof.service.session.AccessTokens
import masroof.service.session.Sessions
import masroof.service.session.WorldMaker
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.module
import java.util.zip.GZIPInputStream
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A clock that moves only when the test says so. It starts on a Thursday noon in Dubai. */
class TestClock(
    private var now: Instant = Instant.parse("2026-12-24T08:00:00Z"),
) : Clock {
    override fun now(): Instant = now

    fun advance(by: Duration) {
        now += by
    }
}

/** An answer, compared with the contract before a test sees it. */
class Reply(
    val status: Int,
    val headers: Headers,
    val bytes: ByteArray,
) {
    /** Readable also when a test has asked for a compressed answer. */
    val text: String
        get() {
            val isCompressed = headers[HttpHeaders.ContentEncoding] == "gzip"
            return (if (isCompressed) GZIPInputStream(bytes.inputStream()).readBytes() else bytes).decodeToString()
        }

    inline fun <reified T> body(): T = AppJson.decodeFromString(text)

    /** For a refusal: `reply.problem.code shouldBe ProblemCode.stale`. */
    val problem: Problem get() = body()
}

/**
 * The whole service for one test: `service(store) { val karim = visitor(Role.employee); karim.get("/claims").status shouldBe 200 }`.
 * Nothing runs in the background; `jobs.runDue()` does what is waiting. A visitor has three colleagues and nothing else; `worlds = VisitorWorlds()`
 * gives them everything that the demo gives, and `worlds = null` lets things go on in it as well.
 */
fun service(
    store: Store,
    clock: TestClock = TestClock(),
    settings: Map<String, String> = emptyMap(),
    replacements: Module = module {},
    worlds: WorldMaker? = PlainWorld(),
    test: suspend ServiceScope.() -> Unit,
) = testApplication {
    val forTests = mapOf("APP_ENV" to "test", "COOKIE_SECURE" to "false", "TRUSTED_PROXIES" to "1", "STORAGE" to "database")
    val config = (Config.read(forTests + settings) as ConfigResult.Ready).config
    var koin: Koin? = null
    val instead = if (worlds == null) replacements else module { single<WorldMaker> { worlds } }.apply { includes(replacements) }
    application { koin = masroof(config, store, clock, background = false, replacements = instead) }
    startApplication()
    ServiceScope(createClient { followRedirects = false }, store, clock, koin!!).test()
}

class ServiceScope(
    /** For the few addresses that are not in the contract; [send] and everybody who uses it compares the answers with it. */
    val client: HttpClient,
    val store: Store,
    val clock: TestClock,
    val koin: Koin,
) {
    val jobs: Jobs get() = koin.get()

    /** Nobody is signed in. */
    val nobody: Visitor get() = Visitor(this, token = null, me = null)

    /** Comes through the demo door and gets a world of their own. Each has another address, because one address gets ten worlds in an hour. */
    suspend fun visitor(role: Role): Visitor {
        val address = "10.${Random.nextInt(BYTE)}.${Random.nextInt(BYTE)}.${Random.nextInt(BYTE)}"
        val from = mapOf(HttpHeaders.XForwardedFor to address)
        val reply = nobody.post("/auth/demo", DemoSignIn(role, Client.native), headers = from)
        val session = reply.body<Session>()
        return Visitor(this, session.accessToken, session.me)
    }

    suspend fun send(
        method: HttpMethod,
        path: String,
        body: Any?,
        token: String?,
        key: Uuid?,
        headers: Map<String, String>,
    ): Reply {
        val response: HttpResponse =
            client.request("/api$path") {
                this.method = method
                token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
                key?.let { header(Contract.IDEMPOTENCY_KEY, it.toString()) }
                headers.forEach { (name, value) -> header(name, value) }
                when (body) {
                    null -> {}

                    is OutgoingContent -> {
                        setBody(body)
                    }

                    else -> {
                        contentType(ContentType.Application.Json)
                        setBody(body.toString())
                    }
                }
            }
        val reply = Reply(response.status.value, response.headers, response.bodyAsBytes())
        ContractCheck.problems(method, path.substringBefore("?"), reply).shouldBeEmpty()
        return reply
    }
}

private const val BYTE = 256

/** Somebody with a browser or a phone. */
class Visitor(
    @PublishedApi internal val scope: ServiceScope,
    @PublishedApi internal val token: String?,
    private val me: Me?,
) {
    val id: Uuid get() = checkNotNull(me).person.id
    val person get() = checkNotNull(me).person

    /** Somebody else in the same world. */
    suspend fun colleague(role: Role): Visitor {
        val tokens =
            scope.store.write {
                val world =
                    PersonTable
                        .select(
                            PersonTable.worldId,
                        ).where { PersonTable.id eq person.id }
                        .single()[PersonTable.worldId]
                val colleague =
                    PersonTable
                        .select(PersonTable.id)
                        .where { (PersonTable.worldId eq world) and (PersonTable.role eq role) }
                        .first()[PersonTable.id]
                scope.koin.get<Sessions>().begin(colleague, Client.native, worldEndsAt = null)
            }
        val visitor = Visitor(scope, tokens.access, me = null)
        return Visitor(scope, tokens.access, visitor.get("/me").body<Me>())
    }

    suspend fun get(
        path: String,
        headers: Map<String, String> = emptyMap(),
    ): Reply = scope.send(HttpMethod.Get, path, null, token, null, headers)

    /** Every POST gets a new Idempotency-Key, as from the app; a test about repeating gives its own. */
    suspend inline fun <reified T : Any> post(
        path: String,
        body: T,
        key: Uuid = Uuid.random(),
        headers: Map<String, String> = emptyMap(),
    ): Reply = scope.send(HttpMethod.Post, path, written(body), token, key, headers)

    suspend inline fun <reified T : Any> put(
        path: String,
        body: T,
    ): Reply = scope.send(HttpMethod.Put, path, written(body), token, null, emptyMap())

    suspend fun delete(path: String): Reply = scope.send(HttpMethod.Delete, path, null, token, null, emptyMap())

    /** A class of the contract, or a text or JSON object for a request that the classes cannot say. */
    @PublishedApi
    internal inline fun <reified T : Any> written(body: T): Any =
        when (body) {
            is String, is JsonObject, is OutgoingContent -> body
            else -> AppJson.encodeToString(body)
        }

    companion object {
        val tokenLife: Duration = AccessTokens.LIFE
    }
}
