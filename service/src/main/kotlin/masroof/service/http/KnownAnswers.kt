package masroof.service.http

import kotlinx.datetime.LocalDate
import masroof.core.calendar.Dubai
import masroof.service.session.Caller
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Open pages ask every few seconds whether something is new, nearly always for nothing. PostgreSQL can say so by itself: two equal snapshots
 * see the same data, whoever has written in between and from wherever. So for an answer that somebody got we remember the snapshot from before
 * it was made. As long as the snapshot and the day are the same, so is the answer, and nobody has to make it again to find that out.
 *
 * The snapshot comes along when the session is looked up ([Caller.snapshot]), so an unchanged page costs this one query.
 */
class KnownAnswers(
    private val clock: Clock,
) {
    private class Known(
        val snapshot: String,
        val day: LocalDate,
        val until: Instant,
        val tag: String,
    )

    private val answers =
        object : LinkedHashMap<String, Known>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, Known>) = size > MOST
        }

    /** How many answers nobody had to make since the server started. */
    var spared = 0L
        private set

    /** The tag of the answer that this person got from this address, if it still is the right one and the client has it: one of [has]. */
    fun stillGood(
        caller: Caller,
        address: String,
        has: Collection<String>,
    ): String? {
        if (has.isEmpty()) return null
        val now = clock.now()
        return synchronized(answers) {
            answers[keyOf(caller, address)]
                ?.takeIf { it.snapshot == caller.snapshot && it.day == Dubai.dayOf(now) && now < it.until && it.tag in has }
                ?.also { spared++ }
                ?.tag
        }
    }

    fun keep(
        caller: Caller,
        address: String,
        tag: String,
    ) {
        val now = clock.now()
        val known = Known(caller.snapshot, Dubai.dayOf(now), now + GOOD_FOR, tag)
        synchronized(answers) { answers[keyOf(caller, address)] = known }
    }

    private fun keyOf(
        caller: Caller,
        address: String,
    ) = "${caller.id} $address"

    private companion object {
        const val MOST = 5_000

        /** Nothing in an answer depends on the hour. Should something do so one day, it is wrong for minutes and not for a day. */
        val GOOD_FOR = 10.minutes
    }
}
