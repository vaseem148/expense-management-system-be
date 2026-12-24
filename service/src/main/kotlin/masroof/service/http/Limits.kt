package masroof.service.http

import masroof.core.calendar.Dubai
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.db.RateWindowTable
import masroof.service.db.Store
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.minus
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsertReturning
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Counts what must not happen too often: passwords tried, worlds made, receipts read by Claude. The counters lie in the database, so
 * a restart does not empty them.
 */
class Limits(
    private val store: Store,
    private val clock: Clock,
) {
    /** Counts this attempt, and refuses it when there were [most] already. In a transaction of its own: a failed attempt counts too. */
    suspend fun count(
        what: String,
        most: Int,
        every: Duration,
    ) {
        val now = clock.now()
        val startsAt = startOf(now, every)
        if (hit(what, startsAt) > most) {
            val seconds = (startsAt + every - now).inWholeSeconds.toInt().coerceAtLeast(1)
            refuse(ProblemCode.too_many_requests, ProblemDetails(seconds = seconds))
        }
    }

    /** The same for work in the background, where nobody is there to be refused. */
    suspend fun allows(
        what: String,
        most: Int,
        every: Duration,
    ): Boolean = hit(what, startOf(clock.now(), every)) <= most

    /** For an attempt that turned out well and shall not count: a password that was right. */
    suspend fun takeBack(
        what: String,
        every: Duration,
    ) {
        val window = startOf(clock.now(), every)
        val counter = (RateWindowTable.key eq what.take(KEY_LENGTH)) and (RateWindowTable.startsAt eq window)
        store.write {
            // A counter begins at one: the last hit goes together with its row.
            val gone = RateWindowTable.deleteWhere { counter and (hits eq 1) }
            if (gone == 0) RateWindowTable.update({ counter }) { it[hits] = hits - 1 }
        }
    }

    /** Counters of the past are of no use to anybody. */
    suspend fun forget() {
        store.write { RateWindowTable.deleteWhere { startsAt less clock.now() - KEPT } }
    }

    private suspend fun hit(
        what: String,
        window: Instant,
    ): Int =
        store.write {
            RateWindowTable
                .upsertReturning(
                    returning = listOf(RateWindowTable.hits),
                    onUpdate = { it[RateWindowTable.hits] = RateWindowTable.hits + 1 },
                ) {
                    it[key] = what.take(KEY_LENGTH)
                    it[startsAt] = window
                    it[hits] = 1
                }.single()[RateWindowTable.hits]
        }

    /** Counted from midnight in Dubai, so that a limit for a day begins with the day of the people here. */
    private fun startOf(
        now: Instant,
        every: Duration,
    ): Instant {
        val length = every.inWholeSeconds
        val midnight = Dubai.startOf(Dubai.dayOf(now)).epochSeconds
        return Instant.fromEpochSeconds(midnight + (now.epochSeconds - midnight) / length * length)
    }

    private companion object {
        const val KEY_LENGTH = 200
        val KEPT = 2.days
    }
}
