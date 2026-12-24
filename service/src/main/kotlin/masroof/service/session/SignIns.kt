package masroof.service.session

import masroof.core.expense.Role
import masroof.service.account.FirstAdministrator
import masroof.service.account.Passwords
import masroof.service.api.DemoSignIn
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.SignIn
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.PersonTable
import masroof.service.db.Store
import masroof.service.db.WorldKind
import masroof.service.db.WorldTable
import masroof.service.db.lockPeople
import masroof.service.http.Limits
import masroof.service.http.refuse
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.min
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Writes the world of a new visitor. Called in the transaction of the sign-in, when the row of the world is there already. */
fun interface WorldMaker {
    /** @return the person of the world who has [role]; the visitor is signed in as this person. */
    fun fill(
        worldId: Uuid,
        role: Role,
        now: Instant,
    ): Uuid
}

/** The two doors: e-mail with password, and one click into the demo. */
class SignIns(
    private val store: Store,
    private val clock: Clock,
    private val sessions: Sessions,
    private val passwords: Passwords,
    private val limits: Limits,
    private val worlds: WorldMaker,
    private val firstAdministrator: FirstAdministrator,
    private val demo: Boolean,
) {
    /**
     * Attempts are counted before the password is looked at, so many at once do not get through either. One that was right does not count: from an
     * office with one address more than ten people may sign in on a Monday morning.
     *
     * The limits belong to the address, never to the account alone. Otherwise anybody could keep somebody else out by typing wrong passwords.
     */
    suspend fun signIn(
        wanted: SignIn,
        address: String,
    ): Tokens {
        val email = wanted.email.trim().lowercase()
        val network = networkOf(address)
        val counted = listOf("sign-in $network" to MOST_FROM_ADDRESS, "sign-in $network $email" to MOST_FOR_ACCOUNT)
        counted.forEach { (what, most) -> limits.count(what, most, ATTEMPTS_FOR) }
        firstAdministrator.makeFor(email)

        val person =
            store.read {
                PersonTable
                    .select(PersonTable.id, PersonTable.passwordHash)
                    .where {
                        (PersonTable.worldId eq COMPANY_WORLD) and (PersonTable.email eq email) and
                            (PersonTable.active eq true)
                    }.singleOrNull()
            }
        val hash = person?.get(PersonTable.passwordHash)
        // Also without a person: the answer takes as long, so it does not say which e-mails exist.
        val isRight = passwords.matches(wanted.password, hash)
        if (person == null || !isRight) refuse(ProblemCode.wrong_credentials)
        counted.forEach { (what, _) -> limits.takeBack(what, ATTEMPTS_FOR) }
        return store.write { begin(person[PersonTable.id], hash!!, wanted) }
    }

    /** Computing takes a while. Whoever changed the password in that time has ended all other sessions, so none may begin with the old one. */
    private fun JdbcTransaction.begin(
        personId: Uuid,
        hash: String,
        wanted: SignIn,
    ): Tokens {
        lockPeople(listOf(personId))
        val isStillRight = (PersonTable.id eq personId) and (PersonTable.passwordHash eq hash) and (PersonTable.active eq true)
        if (PersonTable.select(PersonTable.id).where { isStillRight }.empty()) refuse(ProblemCode.wrong_credentials)
        return sessions.begin(personId, wanted.client, worldEndsAt = null)
    }

    suspend fun signInToDemo(
        wanted: DemoSignIn,
        address: String,
    ): Tokens {
        if (!demo) refuse(ProblemCode.demo_off)
        limits.count("demo ${networkOf(address)}", MOST_VISITS, every = 1.hours)
        return store.write {
            val now = clock.now()
            checkRoom(now)
            val worldId = Uuid.generateV7()
            WorldTable.insert {
                it[id] = worldId
                it[kind] = WorldKind.visitor
                it[createdAt] = now
                it[endsAt] = now + VISIT
            }
            sessions.begin(worlds.fill(worldId, wanted.role, now), wanted.client, worldEndsAt = now + VISIT)
        }
    }

    /** The database of the demo is small. When it is full, the next visitor is told how long it takes until the first visit ends. */
    private fun checkRoom(now: Instant) {
        val count = WorldTable.id.count()
        val firstEnd = WorldTable.endsAt.min()
        val row = WorldTable.select(count, firstEnd).where { WorldTable.kind eq WorldKind.visitor }.single()
        if (row[count] < MOST_WORLDS) return
        val wait: Duration = (row[firstEnd]!! - now).coerceAtLeast(1.minutes)
        refuse(ProblemCode.too_many_requests, ProblemDetails(seconds = wait.inWholeSeconds.toInt()))
    }

    companion object {
        val VISIT = 2.days
        const val MOST_WORLDS = 400L
        private val ATTEMPTS_FOR = 15.minutes

        /** A whole office sits behind one address, and a curious person opens all four doors. */
        private const val MOST_VISITS = 30
        private const val MOST_FROM_ADDRESS = 10
        private const val MOST_FOR_ACCOUNT = 5
    }
}
