package masroof.service.demo

import io.kotest.matchers.collections.shouldBeEmpty
import masroof.service.ServiceScope
import masroof.service.Visitor
import masroof.service.api.ApprovalPage
import masroof.service.db.JobTable
import masroof.service.isFine
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** What was due in this time is done, step after step: one thing is often the reason for the next. */
internal suspend fun ServiceScope.timeGoesBy(time: Duration) {
    var left = time
    while (left > Duration.ZERO) {
        val step = minOf(left, if (left > 30.minutes) 5.minutes else 10.seconds)
        clock.advance(step)
        jobs.runDue()
        left -= step
    }
    store
        .read {
            JobTable
                .select(JobTable.kind, JobTable.lastError)
                .where {
                    JobTable.lastError.isNotNull()
                }.map { it[JobTable.lastError] }
        }.shouldBeEmpty()
}

internal suspend fun Visitor.approvals(): List<Uuid> =
    get("/approvals?limit=100")
        .isFine()
        .body<ApprovalPage>()
        .items
        .map { it.claim.id }
