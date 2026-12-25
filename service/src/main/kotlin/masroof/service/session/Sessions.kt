package masroof.service.session

import masroof.service.api.Client
import masroof.service.api.ProblemCode
import masroof.service.db.CurrentSnapshot
import masroof.service.db.PersonTable
import masroof.service.db.RefreshTokenTable
import masroof.service.db.SessionTable
import masroof.service.db.Store
import masroof.service.db.WorldTable
import masroof.service.http.refuse
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption.PostgreSQL.ForUpdate
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What a client gets when a session begins or goes on. The refresh token exists only here and at the client. */
class Tokens(
    val personId: Uuid,
    val client: Client,
    val access: String,
    val refresh: String,
    val endsAt: Instant,
)

/**
 * Sessions with a refresh token that changes with every use. Only its hash is stored. A token that was used is good for 30 more
 * seconds, because two tabs may refresh at the same moment; after that somebody has a copy of it, and the session ends for both.
 */
class Sessions(
    private val store: Store,
    private val clock: Clock,
    private val accessTokens: AccessTokens,
    private val random: SecureRandom = SecureRandom(),
) {
    /** Inside a transaction. A session of a visitor is over when the visitor's world is. */
    fun begin(
        personId: Uuid,
        client: Client,
        worldEndsAt: Instant?,
    ): Tokens {
        val now = clock.now()
        val sessionId = Uuid.generateV7()
        val endsAt = endOf(now, worldEndsAt)
        SessionTable.insert {
            it[id] = sessionId
            it[SessionTable.personId] = personId
            it[SessionTable.client] = client
            it[createdAt] = now
            it[lastUsedAt] = now
            it[expiresAt] = endsAt
        }
        return tokens(personId, sessionId, client, endsAt, now)
    }

    suspend fun refresh(token: String?): Tokens {
        val hash = token?.let(::hashOf) ?: refuse(ProblemCode.signed_out)
        // The end of a stolen session has to be stored, so the refusal comes after the transaction and not out of it.
        return store.write { refreshed(hash) } ?: refuse(ProblemCode.signed_out)
    }

    private fun refreshed(hash: ByteArray): Tokens? {
        val now = clock.now()
        val row =
            RefreshTokenTable
                .join(SessionTable, JoinType.INNER, RefreshTokenTable.sessionId, SessionTable.id)
                .join(PersonTable, JoinType.INNER, SessionTable.personId, PersonTable.id)
                .join(WorldTable, JoinType.INNER, PersonTable.worldId, WorldTable.id)
                .select(RefreshTokenTable.usedAt, SessionTable.id, SessionTable.personId, SessionTable.client, WorldTable.endsAt)
                .where { (RefreshTokenTable.hash eq hash) and isAlive(now) }
                // Never the person: whoever changes something about a person locks the person first and the sessions after.
                .forUpdate(ForUpdate(ofTables = arrayOf(RefreshTokenTable, SessionTable)))
                .singleOrNull() ?: return null
        val sessionId = row[SessionTable.id]
        val usedAt = row[RefreshTokenTable.usedAt]
        if (usedAt != null && now - usedAt > STILL_GOOD) {
            SessionTable.update({ SessionTable.id eq sessionId }) { it[revokedAt] = now }
            return null
        }
        if (usedAt == null) {
            RefreshTokenTable.update({ RefreshTokenTable.hash eq hash }) { it[RefreshTokenTable.usedAt] = now }
        }
        RefreshTokenTable.deleteWhere {
            (RefreshTokenTable.sessionId eq sessionId) and
                (RefreshTokenTable.usedAt less now - REMEMBERED)
        }
        val endsAt = endOf(now, row[WorldTable.endsAt])
        SessionTable.update({ SessionTable.id eq sessionId }) {
            it[lastUsedAt] = now
            it[expiresAt] = endsAt
        }
        return tokens(row[SessionTable.personId], sessionId, row[SessionTable.client], endsAt, now)
    }

    /** Ends the session of this refresh token; says nothing when there is none. */
    suspend fun end(token: String?) {
        val hash = token?.let(::hashOf) ?: return
        store.write {
            RefreshTokenTable
                .select(RefreshTokenTable.sessionId)
                .where { RefreshTokenTable.hash eq hash }
                .singleOrNull()
                ?.let { row ->
                    SessionTable.update({
                        (SessionTable.id eq row[RefreshTokenTable.sessionId]) and
                            SessionTable.revokedAt.isNull()
                    }) {
                        it[revokedAt] = clock.now()
                    }
                }
        }
    }

    /** Inside a transaction: a new password, another role or a person who left ends what was open elsewhere. */
    fun endAll(
        personId: Uuid,
        except: Uuid? = null,
    ) {
        val open = (SessionTable.personId eq personId) and SessionTable.revokedAt.isNull()
        SessionTable
            .select(SessionTable.id)
            .where { open }
            .map { it[SessionTable.id] }
            .filter { it != except }
            .forEach { id -> SessionTable.update({ SessionTable.id eq id }) { it[revokedAt] = clock.now() } }
    }

    suspend fun caller(accessToken: String?): Caller {
        val content = accessToken?.let(accessTokens::read) ?: refuse(ProblemCode.signed_out)
        val row =
            store.read {
                SessionTable
                    .join(PersonTable, JoinType.INNER, SessionTable.personId, PersonTable.id)
                    .join(WorldTable, JoinType.INNER, PersonTable.worldId, WorldTable.id)
                    .select(
                        PersonTable.id,
                        PersonTable.worldId,
                        PersonTable.role,
                        PersonTable.departmentId,
                        SessionTable.id,
                        CurrentSnapshot,
                    ).where {
                        (SessionTable.id eq content.sessionId) and (PersonTable.id eq content.personId) and
                            isAlive(clock.now())
                    }.singleOrNull()
            }
        return row?.toCaller() ?: refuse(ProblemCode.signed_out)
    }

    private fun ResultRow.toCaller() =
        Caller(
            id = this[PersonTable.id],
            worldId = this[PersonTable.worldId],
            role = this[PersonTable.role],
            departmentId = this[PersonTable.departmentId],
            sessionId = this[SessionTable.id],
            snapshot = this[CurrentSnapshot],
        )

    private fun isAlive(now: Instant) =
        SessionTable.revokedAt.isNull() and
            (SessionTable.expiresAt greater now) and
            (PersonTable.active eq true) and
            (WorldTable.endsAt.isNull() or (WorldTable.endsAt greater now))

    private fun tokens(
        personId: Uuid,
        sessionId: Uuid,
        client: Client,
        endsAt: Instant,
        now: Instant,
    ): Tokens {
        val refresh = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))
        RefreshTokenTable.insert {
            it[hash] = hashOf(refresh)
            it[RefreshTokenTable.sessionId] = sessionId
            it[createdAt] = now
        }
        return Tokens(personId, client, accessTokens.make(AccessTokens.Content(personId, sessionId)), refresh, endsAt)
    }

    private fun endOf(
        now: Instant,
        worldEndsAt: Instant?,
    ): Instant = minOf(now + LIFE, worldEndsAt ?: Instant.DISTANT_FUTURE)

    /** The token is 32 random bytes: nobody can guess it, so a fast hash is enough. */
    private fun hashOf(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())

    companion object {
        val LIFE = 30.days
        private val STILL_GOOD = 30.seconds
        private val REMEMBERED = 7.days
        private const val TOKEN_BYTES = 32
    }
}
