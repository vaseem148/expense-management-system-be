package masroof.service.claim

import masroof.core.claim.HistoryKind
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.fils
import masroof.service.db.ClaimEventTable
import masroof.service.db.ClaimSumView
import masroof.service.db.ClaimTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** What has happened with a claim, line by line. */
internal object ClaimHistory {
    /** The words belong to the first line; what the program adds after it has none. */
    fun write(
        tx: JdbcTransaction,
        claimId: Uuid,
        kinds: List<HistoryKind>,
        by: Uuid,
        words: String,
        now: Instant,
    ) {
        kinds.forEachIndexed { index, kind ->
            ClaimEventTable.insert {
                it[ClaimEventTable.claimId] = claimId
                it[ClaimEventTable.kind] = kind
                it[byId] = by
                it[text] = if (index == 0) words else ""
                it[at] = now
            }
        }
        kinds.firstNotNullOfOrNull(inFeed::get)?.let { tell(tx, claimId, it, by, now) }
    }

    /** The feed names the claim and what it is worth; the words stay in the claim, where not everybody reads them. */
    private fun tell(
        tx: JdbcTransaction,
        claimId: Uuid,
        kind: ActivityKind,
        by: Uuid,
        now: Instant,
    ) {
        val claim =
            ClaimTable
                .join(ClaimSumView, JoinType.INNER, ClaimTable.id, ClaimSumView.claimId)
                .select(ClaimTable.worldId, ClaimTable.ownerId, ClaimTable.title, ClaimSumView.totalFils)
                .where { ClaimTable.id eq claimId }
                .single()
        ActivityLog.add(
            tx,
            worldId = claim[ClaimTable.worldId],
            kind = kind,
            at = now,
            by = by,
            about = claim[ClaimTable.title],
            link = Link(LinkKind.claim, claimId.toString()),
            ownerId = claim[ClaimTable.ownerId],
            amount = claim[ClaimSumView.totalFils].fils(),
        )
    }

    /** A new draft is nobody's business, and payments are told as a whole. */
    private val inFeed =
        mapOf(
            HistoryKind.submitted to ActivityKind.claim_submitted,
            HistoryKind.withdrawn to ActivityKind.claim_withdrawn,
            HistoryKind.manager_approved to ActivityKind.claim_approved,
            HistoryKind.finance_approved to ActivityKind.claim_approved,
            HistoryKind.changes_requested to ActivityKind.claim_sent_back,
            HistoryKind.rejected to ActivityKind.claim_rejected,
            HistoryKind.commented to ActivityKind.claim_commented,
        )
}
