package masroof.service.jobs

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import masroof.service.db.JobState
import masroof.service.db.JobTable
import masroof.service.db.Store
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Transaction
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.StatementInterceptor
import org.jetbrains.exposed.v1.core.vendors.ForUpdateOption
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Work for later, kept in the table `job`. A job is written in the transaction of what causes it, so it exists exactly when that was
 * committed. It may run twice (when the server dies in the middle), so work must not mind being done again.
 *
 * Nobody asks the database every second: the runner sleeps until the next job is due or until somebody adds one. A database that
 * goes to sleep when nothing happens can do so.
 */
class Jobs(
    private val store: Store,
    private val clock: Clock,
) {
    private class Regular(
        val every: Duration,
    )

    private class Job(
        val id: Long,
        val kind: String,
        val payload: JsonObject,
        val attempt: Int,
        val attempts: Int,
    )

    private val log = LoggerFactory.getLogger(Jobs::class.java)
    private val work = mutableMapOf<String, suspend (JsonObject) -> Unit>()
    private val regular = mutableMapOf<String, Regular>()
    private val added = Channel<Unit>(Channel.CONFLATED)

    /** Says what is to be done for jobs of this [kind]. */
    fun on(
        kind: String,
        work: suspend (JsonObject) -> Unit,
    ) {
        require(this.work.put(kind, work) == null) { "$kind is done twice" }
    }

    /** Work that comes again, [every] so often after it has ended. The first time is at the start of the server. */
    fun regularly(
        kind: String,
        every: Duration,
        work: suspend () -> Unit,
    ) {
        on(kind) { work() }
        regular[kind] = Regular(every)
    }

    /** Inside a transaction. With a [dedupeKey] nothing is added while a job with the same key still waits. */
    fun add(
        kind: String,
        payload: JsonObject = JsonObject(emptyMap()),
        runAt: Instant = clock.now(),
        dedupeKey: String? = null,
    ) {
        JobTable.insertIgnore {
            it[JobTable.kind] = kind
            it[JobTable.payload] = payload
            it[JobTable.runAt] = runAt
            it[JobTable.dedupeKey] = dedupeKey
            it[createdAt] = clock.now()
        }
        TransactionManager.current().registerInterceptor(
            object : StatementInterceptor {
                override fun afterCommit(transaction: Transaction) {
                    added.trySend(Unit)
                }
            },
        )
    }

    /** Runs as long as the server does. */
    suspend fun run() {
        while (true) {
            try {
                addRegular()
                while (true) {
                    if (!runNext()) sleep()
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                log.warn("The jobs wait for the database: {}", cause.message)
                delay(PAUSE_AFTER_TROUBLE)
            }
        }
    }

    /** Everything that is due now, one after the other. Tests call this instead of waiting. */
    suspend fun runDue() {
        do {
            val wasThere = runNext()
        } while (wasThere)
    }

    private suspend fun runNext(): Boolean {
        val job = take() ?: return false
        try {
            withTimeout(LEASE - 10.seconds) { work.getValue(job.kind)(job.payload) }
            store.write { end(job) }
        } catch (cause: CancellationException) {
            // The server stops, or the work took too long. In both cases the lease runs out and the job is taken again.
            if (cause !is kotlinx.coroutines.TimeoutCancellationException) throw cause
            log.error("Job {} {} took longer than its lease", job.kind, job.id)
        } catch (cause: Exception) {
            log.error("Job {} {} failed, attempt {} of {}", job.kind, job.id, job.attempt, job.attempts, cause)
            store.write { postpone(job, cause) }
        }
        return true
    }

    private suspend fun take(): Job? =
        store.write {
            val now = clock.now()
            val isWaiting = (JobTable.state eq JobState.waiting) and (JobTable.runAt lessEq now)
            val isAbandoned = (JobTable.state eq JobState.running) and (JobTable.leaseUntil less now)
            val row =
                JobTable
                    .selectAll()
                    .where { (JobTable.kind inList work.keys) and (isWaiting or isAbandoned) }
                    .orderBy(JobTable.runAt to SortOrder.ASC, JobTable.id to SortOrder.ASC)
                    .limit(1)
                    .forUpdate(ForUpdateOption.PostgreSQL.ForUpdate(ForUpdateOption.PostgreSQL.MODE.SKIP_LOCKED))
                    .singleOrNull() ?: return@write null
            val attempt = row[JobTable.attempts] + 1
            JobTable.update({ JobTable.id eq row[JobTable.id] }) {
                it[state] = JobState.running
                it[leaseUntil] = now + LEASE
                it[attempts] = attempt
            }
            Job(row[JobTable.id], row[JobTable.kind], row[JobTable.payload], attempt, row[JobTable.maxAttempts])
        }

    private fun end(job: Job) {
        JobTable.deleteWhere { JobTable.id eq job.id }
        regular[job.kind]?.let { add(job.kind, runAt = clock.now() + it.every, dedupeKey = job.kind) }
    }

    private fun postpone(
        job: Job,
        cause: Exception,
    ) {
        val again = job.attempt < job.attempts || job.kind in regular
        JobTable.update({ JobTable.id eq job.id }) {
            it[state] = if (again) JobState.waiting else JobState.failed
            it[leaseUntil] = null
            it[runAt] = clock.now() + 30.seconds * (job.attempt * job.attempt).coerceAtMost(MOST_PATIENCE)
            it[lastError] = "${cause::class.simpleName}: ${cause.message}".take(ERROR_LENGTH)
        }
    }

    private suspend fun addRegular() {
        store.write { for (kind in regular.keys) add(kind, dedupeKey = kind) }
    }

    private suspend fun sleep() {
        val next =
            store.read {
                JobTable
                    .select(JobTable.state, JobTable.runAt, JobTable.leaseUntil)
                    .where {
                        (JobTable.kind inList work.keys) and
                            (JobTable.state inList listOf(JobState.waiting, JobState.running))
                    }.mapNotNull {
                        if (it[JobTable.state] == JobState.waiting) it[JobTable.runAt] else it[JobTable.leaseUntil]
                    }.minOrNull()
            }
        val pause = next?.let { (it - clock.now()).coerceIn(SHORTEST_SLEEP, LONGEST_SLEEP) } ?: LONGEST_SLEEP
        withTimeoutOrNull(pause) { added.receive() }
    }

    private companion object {
        val LEASE = 5.minutes
        val PAUSE_AFTER_TROUBLE = 5.seconds
        val SHORTEST_SLEEP = 50.milliseconds
        val LONGEST_SLEEP = 6.hours
        const val MOST_PATIENCE = 120
        const val ERROR_LENGTH = 500
    }
}
