package masroof.service.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64

/** What one hash costs. The default is what OWASP recommends at least: 19 MiB, two passes, one lane. */
data class PasswordCost(
    val memoryKib: Int = 19_456,
    val passes: Int = 2,
    val lanes: Int = 1,
)

/**
 * Passwords as Argon2id, written as every other program writes it (`$argon2id$v=19$m=19456,t=2,p=1$salt$hash`).
 *
 * The whole server has 512 MB and each hash takes 19 of them, so hashes stand in a queue: when ten people sign in at the same moment, the
 * tenth waits a second; nobody runs out of memory.
 */
class Passwords(
    private val cost: PasswordCost = PasswordCost(),
    private val random: SecureRandom = SecureRandom(),
) {
    private val oneAtATime = Mutex()

    /** Compared with whenever there is no real one, so that the answer for an unknown person takes as long as for a known one. */
    private val nobody = Written(cost, bytes(SALT_BYTES), bytes(HASH_BYTES))

    suspend fun hash(password: String): String {
        val salt = bytes(SALT_BYTES)
        return Written(cost, salt, compute(password, salt, cost, HASH_BYTES)).toString()
    }

    /** False for a wrong password, and also, just as slowly, when there is no hash at all. */
    suspend fun matches(
        password: String,
        hash: String?,
    ): Boolean {
        val written = hash?.let(Written::parse)
        val against = written ?: nobody
        val computed = compute(password, against.salt, against.cost, against.hash.size)
        return MessageDigest.isEqual(computed, against.hash) && written != null
    }

    private suspend fun compute(
        password: String,
        salt: ByteArray,
        cost: PasswordCost,
        length: Int,
    ): ByteArray =
        oneAtATime.withLock {
            withContext(Dispatchers.Default) {
                val generator = Argon2BytesGenerator()
                generator.init(
                    Argon2Parameters
                        .Builder(Argon2Parameters.ARGON2_id)
                        .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                        .withMemoryAsKB(cost.memoryKib)
                        .withIterations(cost.passes)
                        .withParallelism(cost.lanes)
                        .withSalt(salt)
                        .build(),
                )
                // An "é" can be one letter or two, depending on the keyboard. Both are the same password.
                val typed = Normalizer.normalize(password, Normalizer.Form.NFKC).toByteArray()
                ByteArray(length).also { generator.generateBytes(typed, it) }
            }
        }

    private fun bytes(count: Int): ByteArray = ByteArray(count).also(random::nextBytes)

    private class Written(
        val cost: PasswordCost,
        val salt: ByteArray,
        val hash: ByteArray,
    ) {
        override fun toString(): String =
            "\$argon2id\$v=19\$m=${cost.memoryKib},t=${cost.passes},p=${cost.lanes}" +
                "\$${encoder.encodeToString(salt)}\$${encoder.encodeToString(hash)}"

        companion object {
            private val encoder = Base64.getEncoder().withoutPadding()
            private val form =
                Regex(
                    """\${'$'}argon2id\${'$'}v=19\${'$'}m=(\d{1,7}),t=(\d{1,2}),p=(\d{1,2})\${'$'}([A-Za-z0-9+/]+)\${'$'}([A-Za-z0-9+/]+)""",
                )

            fun parse(text: String): Written? =
                form.matchEntire(text)?.destructured?.let { (memory, passes, lanes, salt, hash) ->
                    val cost = PasswordCost(memory.toInt(), passes.toInt(), lanes.toInt())
                    Written(cost, Base64.getDecoder().decode(salt), Base64.getDecoder().decode(hash))
                }
        }
    }

    private companion object {
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
    }
}
