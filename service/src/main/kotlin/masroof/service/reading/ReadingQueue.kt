package masroof.service.reading

import masroof.service.api.Reading
import masroof.service.api.ReadingState
import masroof.service.db.ReceiptTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.min
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption.PostgreSQL.ForNoKeyUpdate
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption.PostgreSQL.MODE
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A receipt that is being read by this server, and by no other one until the lease ends. */
data class Turn(
    val receiptId: Uuid,
    val ownerId: Uuid,
    val worldId: Uuid,
    /** Also the proof that it is still our turn: whoever takes the receipt over after the lease counts one up. */
    val attempt: Int,
)

/**
 * The receipts that wait to be read. The rows themselves are the queue: a receipt and its place in the queue are written together or not at
 * all, and a server that dies while reading loses nothing, because another one takes the receipt when the lease is over.
 *
 * Only the row of the receipt is locked here, never the person, and nothing else after it.
 */
object ReadingQueue {
    /** Longer than the slowest reading: both readers one after the other on a small server. */
    private val lease = 3.minutes
    private val pause = 5.seconds

    /** Somebody looks at the screen and waits. After three times it will not work a fourth time either. */
    const val MOST_ATTEMPTS = 3

    /** The longest waiting receipt that nobody else is reading. */
    fun JdbcTransaction.takeTurn(now: Instant): Turn? {
        val row =
            ReceiptTable
                .select(ReceiptTable.id, ReceiptTable.ownerId, ReceiptTable.worldId, ReceiptTable.attempts)
                .where {
                    ((ReceiptTable.state eq ReadingState.waiting) and (ReceiptTable.queuedAt lessEq now)) or
                        ((ReceiptTable.state eq ReadingState.reading) and (ReceiptTable.leaseUntil lessEq now))
                }.orderBy(ReceiptTable.queuedAt)
                .limit(1)
                .forUpdate(ForNoKeyUpdate(MODE.SKIP_LOCKED))
                .singleOrNull() ?: return null
        val attempt = row[ReceiptTable.attempts] + 1
        ReceiptTable.update({ ReceiptTable.id eq row[ReceiptTable.id] }) {
            if (attempt > MOST_ATTEMPTS) {
                it[state] = ReadingState.failed
                it[leaseUntil] = null
            } else {
                it[state] = ReadingState.reading
                it[attempts] = attempt
                it[leaseUntil] = now + lease
            }
        }
        // It killed its server three times. The next one is looked at instead.
        if (attempt > MOST_ATTEMPTS) return takeTurn(now)
        return Turn(row[ReceiptTable.id], row[ReceiptTable.ownerId], row[ReceiptTable.worldId], attempt)
    }

    /** False when it was not our turn any more; then somebody else's result stands there and stays. */
    fun JdbcTransaction.finish(
        turn: Turn,
        result: Reading,
    ): Boolean =
        change(turn) {
            it[ReceiptTable.state] = ReadingState.done
            it[ReceiptTable.reading] = result
        }

    /** It did not work this time: again in some seconds, or not at all when it was the last attempt. */
    fun JdbcTransaction.giveUp(
        turn: Turn,
        now: Instant,
        forGood: Boolean,
    ): Boolean =
        change(turn) {
            val last = forGood || turn.attempt >= MOST_ATTEMPTS
            it[ReceiptTable.state] = if (last) ReadingState.failed else ReadingState.waiting
            it[ReceiptTable.queuedAt] = now + pause * turn.attempt
        }

    /** The server is going down: the next one shall begin at once, and this attempt does not count. */
    fun JdbcTransaction.handBack(
        turn: Turn,
        now: Instant,
    ): Boolean =
        change(turn) {
            it[ReceiptTable.state] = ReadingState.waiting
            it[ReceiptTable.queuedAt] = now
            it[ReceiptTable.attempts] = turn.attempt - 1
        }

    private fun change(
        turn: Turn,
        what: ReceiptTable.(org.jetbrains.exposed.v1.core.statements.UpdateStatement) -> Unit,
    ): Boolean =
        ReceiptTable.update({
            (ReceiptTable.id eq turn.receiptId) and (ReceiptTable.state eq ReadingState.reading) and
                (ReceiptTable.attempts eq turn.attempt)
        }) {
            what(it)
            it[leaseUntil] = null
        } == 1

    /** When there is something to do again, for a server that sleeps until then. Null when the queue is empty. */
    fun JdbcTransaction.nextTurnAt(): Instant? {
        val states = listOf(ReadingState.waiting, ReadingState.reading)
        return ReceiptTable
            .select(ReceiptTable.state, ReceiptTable.queuedAt, ReceiptTable.leaseUntil)
            .where { ReceiptTable.state inList states }
            .orderBy(ReceiptTable.queuedAt, SortOrder.ASC)
            .limit(50)
            .mapNotNull {
                if (it[ReceiptTable.state] ==
                    ReadingState.waiting
                ) {
                    it[ReceiptTable.queuedAt]
                } else {
                    it[ReceiptTable.leaseUntil]
                }
            }.minOrNull()
    }
}
