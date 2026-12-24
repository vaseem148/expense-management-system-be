package masroof.service.session

import com.auth0.jwt.JWT
import com.auth0.jwt.JWTVerifier
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaInstant
import kotlin.uuid.Uuid

/**
 * Short tokens that say which person and which session. The role is not in them: it is read from the database with every request, so
 * a token cannot be older than the truth.
 */
class AccessTokens(
    secret: String,
    private val clock: Clock,
) {
    data class Content(
        val personId: Uuid,
        val sessionId: Uuid,
    )

    private val algorithm = Algorithm.HMAC256(secret)
    private val verifier =
        (JWT.require(algorithm).withIssuer(ISSUER) as JWTVerifier.BaseVerification).build(
            object : java.time.Clock() {
                override fun instant(): Instant = clock.now().toJavaInstant()

                override fun getZone(): ZoneId = ZoneOffset.UTC

                override fun withZone(zone: ZoneId): java.time.Clock = this
            },
        )

    fun make(content: Content): String =
        JWT
            .create()
            .withIssuer(ISSUER)
            .withSubject(content.personId.toString())
            .withClaim(SESSION, content.sessionId.toString())
            .withExpiresAt((clock.now() + LIFE).toJavaInstant())
            .sign(algorithm)

    /** Null for a token that has run out, was changed, or was never one of ours. */
    fun read(token: String): Content? =
        try {
            val content = verifier.verify(token)
            Content(Uuid.parse(content.subject), Uuid.parse(content.getClaim(SESSION).asString()))
        } catch (_: JWTVerificationException) {
            null
        }

    companion object {
        val LIFE: Duration = 15.minutes
        private const val ISSUER = "masroof"
        private const val SESSION = "sid"
    }
}
