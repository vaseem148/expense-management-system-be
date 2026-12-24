package masroof.service.http

import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement
import masroof.service.AppJson
import masroof.service.api.FieldProblemCode
import masroof.service.contract.Contract
import masroof.service.contract.Operation
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import java.security.MessageDigest
import kotlin.uuid.Uuid

/**
 * A request that has passed: the caller may do this, and address, query and body are what the contract asks for. A handler reads its
 * values from here and does not check their form again.
 */
class Request internal constructor(
    val call: ApplicationCall,
    val operation: Operation,
    /** Where the request comes from, for limits. */
    val address: String,
    private val signedIn: Caller?,
    private val inPath: Map<String, String>,
    private val inQuery: Map<String, String>,
    @PublishedApi internal val json: JsonElement?,
    private val content: ByteArray,
    private val idempotency: Idempotency,
) {
    val caller: Caller get() = signedIn ?: error("${operation.id} is public, nobody is signed in")

    /** The id in the address, `/claims/{id}`. Not called `id`, because inside a transaction that is the name of the transaction. */
    val pathId: Uuid get() = Uuid.parse(path("id"))

    fun path(name: String): String = inPath[name] ?: error("${operation.path} has no {$name}")

    val page: Int get() = number("page") ?: 1

    val limit: Int get() = number("limit") ?: LINES_OF_A_PAGE

    fun text(name: String): String? = inQuery[name]

    fun number(name: String): Int? = inQuery[name]?.toInt()

    fun flag(name: String): Boolean? = inQuery[name]?.toBooleanStrict()

    fun uuid(name: String): Uuid? = inQuery[name]?.let(Uuid::parse)

    fun day(name: String): LocalDate? = inQuery[name]?.let(LocalDate::parse)

    fun month(name: String): YearMonth? = inQuery[name]?.let(YearMonth::parse)

    /** A value of a list, such as `state=draft`; the entries of the enum are named as in the contract. */
    inline fun <reified E : Enum<E>> choice(name: String): E? = text(name)?.let { enumValueOf<E>(it) }

    inline fun <reified T> body(): T = AppJson.decodeFromJsonElement(json ?: error("${operation.id} has no JSON body"))

    /**
     * For every operation with an Idempotency-Key: does [work] in one transaction, or gives the answer again when this key has been here.
     * An operation whose body is not JSON says with [of] what makes it the same request.
     */
    suspend fun once(
        of: ByteArray = content,
        work: JdbcTransaction.() -> Answer,
    ): Answer {
        val done = idempotency.once(caller, key(), fingerprint(of), work)
        if (done.replayed) call.response.headers.append("Idempotency-Replayed", "true")
        return done.answer
    }

    private fun key(): Uuid = checkNotNull(call.request.header(Contract.IDEMPOTENCY_KEY)).let(Uuid::parse)

    private fun fingerprint(of: ByteArray): ByteArray =
        MessageDigest
            .getInstance("SHA-256")
            .apply {
                update(operation.id.toByteArray())
                update(inPath.toString().toByteArray())
            }.digest(of)

    internal companion object {
        const val LINES_OF_A_PAGE = 20

        /** The header is part of the contract, but its problem has to be said before anything runs. */
        fun checkKey(call: ApplicationCall) {
            val key = call.request.header(Contract.IDEMPOTENCY_KEY)
            if (key == null) invalid(Contract.IDEMPOTENCY_KEY, FieldProblemCode.required)
            if (runCatching { Uuid.parse(key) }.isFailure) invalid(Contract.IDEMPOTENCY_KEY, FieldProblemCode.format)
        }
    }
}
