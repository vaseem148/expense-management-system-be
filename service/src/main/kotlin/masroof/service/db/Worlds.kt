package masroof.service.db

import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import kotlin.uuid.Uuid

/** The world of the company itself, as it stands in V2__reference_data.sql. Everybody sees it; only real accounts and the program change it. */
val COMPANY_WORLD: Uuid = Uuid.parse("01a2a7ec-2200-7000-8000-000000000001")

/**
 * The beginning of the order in lists of what is to be done: first what somebody can decide about, then what a visitor of the demo may only
 * look at.
 */
internal fun ownFirst(
    worldId: Column<Uuid>,
    own: Uuid,
): Pair<Expression<*>, SortOrder> = (worldId eq own) to SortOrder.DESC
