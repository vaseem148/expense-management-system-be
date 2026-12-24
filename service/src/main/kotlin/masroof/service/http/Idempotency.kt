package masroof.service.http

import io.ktor.http.HttpStatusCode
import masroof.service.api.ProblemCode
import masroof.service.db.IdempotentRequestTable
import masroof.service.db.Store
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

/**
 * A request with an Idempotency-Key happens once. The key, the work and the answer are written in one transaction: either all of them
 * are there or none, so a lost connection can never lead to a second payment. A copy that arrives while the first is still at work
 * waits for it at the primary key and then gets the same answer.
 */
class Idempotency(
    private val store: Store,
    private val clock: Clock,
) {
    data class Done(
        val answer: Answer,
        val replayed: Boolean,
    )

    suspend fun once(
        caller: Caller,
        key: Uuid,
        fingerprint: ByteArray,
        work: JdbcTransaction.() -> Answer,
    ): Done =
        store.write {
            val isFirst =
                IdempotentRequestTable
                    .insertIgnore {
                        it[personId] = caller.id
                        it[IdempotentRequestTable.key] = key
                        it[requestHash] = fingerprint
                        it[createdAt] = clock.now()
                    }.insertedCount > 0
            val row = (IdempotentRequestTable.personId eq caller.id) and (IdempotentRequestTable.key eq key)
            if (isFirst) {
                val answer = work()
                IdempotentRequestTable.update({ row }) {
                    it[status] = answer.status().value
                    it[response] = (answer as? Answer.Json)?.text
                }
                Done(answer, replayed = false)
            } else {
                val before = IdempotentRequestTable.selectAll().where { row }.single()
                if (!before[IdempotentRequestTable.requestHash].contentEquals(fingerprint)) refuse(ProblemCode.key_reused)
                val status = HttpStatusCode.fromValue(checkNotNull(before[IdempotentRequestTable.status]))
                val text = before[IdempotentRequestTable.response]
                Done(if (text == null) Answer.Empty else Answer.Json(status, text), replayed = true)
            }
        }

    suspend fun forget() {
        store.write { IdempotentRequestTable.deleteWhere { createdAt less clock.now() - REMEMBERED } }
    }

    private fun Answer.status(): HttpStatusCode =
        when (this) {
            is Answer.Json -> status
            is Answer.Empty -> HttpStatusCode.NoContent
            is Answer.File -> error("a file is not the answer to a request that happens once")
        }

    private companion object {
        val REMEMBERED = 3.days
    }
}
