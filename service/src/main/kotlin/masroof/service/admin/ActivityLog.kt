package masroof.service.admin

import masroof.core.money.Money
import masroof.service.api.ActivityKind
import masroof.service.api.Link
import masroof.service.db.ActivityTable
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** Who did what. A line is written in the transaction of the thing itself, so nothing that was undone is ever told. */
object ActivityLog {
    /**
     * [worldId] is the world of the thing, [by] is null for the program itself, [about] says in the thing's own words what it is: a
     * merchant, a title, a number, the code of a rule. [ownerId] is the person whose thing it is; the line stands in their feed.
     */
    @Suppress("UnusedParameter", "LongParameterList")
    fun add(
        tx: JdbcTransaction,
        worldId: Uuid,
        kind: ActivityKind,
        at: Instant,
        by: Uuid?,
        about: String,
        link: Link? = null,
        ownerId: Uuid? = null,
        amount: Money? = null,
    ) {
        ActivityTable.insert {
            it[ActivityTable.worldId] = worldId
            it[ActivityTable.kind] = kind
            it[ActivityTable.at] = at
            it[byId] = by
            it[ActivityTable.ownerId] = ownerId
            it[ActivityTable.about] = about.take(LONGEST_ABOUT)
            it[linkKind] = link?.kind
            it[linkId] = link?.id
            it[amountFils] = amount?.amount
        }
    }

    private const val LONGEST_ABOUT = 200
}
