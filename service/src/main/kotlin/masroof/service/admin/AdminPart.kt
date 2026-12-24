package masroof.service.admin

import io.ktor.server.request.header
import masroof.core.rule.RuleCode
import masroof.service.AppJson
import masroof.service.Config
import masroof.service.Part
import masroof.service.account.Passwords
import masroof.service.api.CreatedPerson
import masroof.service.api.NewPerson
import masroof.service.api.PersonUpdate
import masroof.service.api.RuleUpdate
import masroof.service.contract.Contract
import masroof.service.db.Store
import masroof.service.http.Answer
import masroof.service.http.Request
import masroof.service.http.created
import masroof.service.http.ok
import org.koin.dsl.module
import java.math.BigInteger
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** What an administrator does: rules, people, and reading what happened. */
val adminPart =
    Part(
        module =
            module {
                single { RuleEditor(get()) }
                single { PeopleEditor(get(), get()) }
                single { ActivityReader() }
                single { FirstPasswords(get<Config>().jwtSecret) }
            },
        operations = { koin ->
            val store = koin.get<Store>()
            val rules = koin.get<RuleEditor>()
            val people = koin.get<PeopleEditor>()
            val activity = koin.get<ActivityReader>()

            on("listRules") { ok(store.read { rules.list(this, caller) }) }
            on("updateRule") {
                val wanted = body<RuleUpdate>()
                ok(store.write { rules.update(this, caller, RuleCode.valueOf(path("code")), wanted) })
            }
            on("listPeople") {
                val filter = PeopleFilter(choice("role"), uuid("departmentId"), flag("active"), text("q"))
                ok(store.read { people.list(caller, filter, page, limit) })
            }
            on("createPerson") {
                val wanted = body<NewPerson>()
                // Nobody signs in to a visitor's world with a password.
                val password = if (caller.isVisitor) null else koin.get<FirstPasswords>().of(this)
                val hash = password?.let { koin.get<Passwords>().hash(it) }
                val answer = once { created(CreatedPerson(people.create(this, caller, wanted, hash), password = null)) }
                if (password == null) answer else answer.with(password)
            }
            on("updatePerson") {
                val wanted = body<PersonUpdate>()
                ok(store.write { people.update(this, caller, pathId, wanted) })
            }
            on("listActivity") {
                val filter = ActivityFilter(choice("group"), choice("kind"), uuid("personId"), day("from"), day("to"))
                ok(store.read { activity.list(this, caller, filter, page, limit) })
            }
        },
    )

/** The answer that is stored for a repeated request has no password in it; it is put in on the way out. */
private fun Answer.with(password: String): Answer {
    val answer = this as Answer.Json
    return answer.copy(
        text = AppJson.encodeToString(AppJson.decodeFromString<CreatedPerson>(answer.text).copy(password = password)),
    )
}

/**
 * The first password of a new person, shown once. It is computed from the key of the request and a secret of the server, so the same request gives the same
 * password again when the first answer was lost, and it is stored nowhere: the database only has its hash.
 */
class FirstPasswords(
    secret: String,
) {
    private val key = SecretKeySpec("first password $secret".toByteArray(), ALGORITHM)

    fun of(request: Request): String = of("${request.caller.id} ${request.call.request.header(Contract.IDEMPOTENCY_KEY)}")

    internal fun of(request: String): String {
        var rest = BigInteger(1, Mac.getInstance(ALGORITHM).apply { init(key) }.doFinal(request.toByteArray()))
        val letters =
            List(LENGTH) {
                val (more, letter) = rest.divideAndRemainder(BigInteger.valueOf(SIGNS.length.toLong()))
                rest = more
                SIGNS[letter.toInt()]
            }
        return letters.chunked(GROUP).joinToString("-") { it.joinToString("") }
    }

    private companion object {
        const val ALGORITHM = "HmacSHA256"

        /** Without those that look alike on paper: 0 and O, 1 and l and I. */
        const val SIGNS = "abcdefghijkmnpqrstuvwxyz23456789"
        const val LENGTH = 20
        const val GROUP = 5
    }
}
