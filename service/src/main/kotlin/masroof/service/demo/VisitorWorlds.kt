package masroof.service.demo

import masroof.core.demo.SmallWorld
import masroof.core.expense.Role
import masroof.service.session.WorldMaker
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * Gives every visitor a world of their own, in the transaction of the sign-in: whoever comes in finds everything there.
 *
 * With a [bell] things go on in it while the visitor looks around ([VisitorLife]).
 */
class VisitorWorlds(
    private val bell: Bell? = null,
) : WorldMaker {
    override fun fill(
        worldId: Uuid,
        role: Role,
        now: Instant,
    ): Uuid {
        val tx = TransactionManager.current()
        val world = SmallWorld(worldId, role, now, tx.groundOf(worldId))
        BooksWriter(tx, worldId).write(world.books())
        bell?.sceneLater(worldId, 0, VisitorLife.first)
        return world.visitor
    }
}
