package masroof.service.demo

import masroof.service.db.Store
import masroof.service.db.WorldKind
import masroof.service.db.WorldTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Clock

/**
 * A visit is over after two days, and with it goes everything that belongs to it. The files of its receipts are swept up afterwards: nobody knows
 * them any more.
 */
class VisitEnds(
    private val store: Store,
    private val clock: Clock,
) {
    suspend fun forgetAll() {
        val isOver = (WorldTable.kind eq WorldKind.visitor) and (WorldTable.endsAt lessEq clock.now())
        val worlds = store.read { WorldTable.select(WorldTable.id).where(isOver).map { it[WorldTable.id] } }
        // One after the other: a visitor who is there does not have to wait for all of them.
        for (id in worlds) store.write { exec("select forget_world('$id')") {} }
    }
}
