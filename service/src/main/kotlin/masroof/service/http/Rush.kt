package masroof.service.http

import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import kotlin.time.Clock

/**
 * Stops who asks more often than any person can. Counted in memory and by the minute, so it costs nothing and forgets everything with a restart;
 * what has to be counted exactly, such as passwords that were tried, is the task of [Limits].
 */
class Rush(
    private val clock: Clock,
) {
    private val hits = HashMap<String, Int>()
    private var minute = 0L

    fun count(
        who: String,
        most: Int,
    ) {
        val seconds = clock.now().epochSeconds
        val sofar =
            synchronized(hits) {
                if (seconds / MINUTE != minute || hits.size > MOST_KEYS) {
                    hits.clear()
                    minute = seconds / MINUTE
                }
                hits.merge(who, 1, Int::plus) ?: 1
            }
        if (sofar > most) refuse(ProblemCode.too_many_requests, ProblemDetails(seconds = (MINUTE - seconds % MINUTE).toInt()))
    }

    companion object {
        /** A whole office behind one address, each with a page that asks every five seconds. */
        const val REQUESTS_OF_AN_ADDRESS = 3_000
        const val REQUESTS_OF_A_PERSON = 900
        const val CHANGES_OF_A_PERSON = 120
        private const val MINUTE = 60L
        private const val MOST_KEYS = 50_000
    }
}
