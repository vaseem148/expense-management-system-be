package masroof.service.session

import masroof.core.expense.Role
import masroof.service.api.ProblemCode
import masroof.service.db.COMPANY_WORLD
import masroof.service.http.refuse
import kotlin.uuid.Uuid

/** Who asks, as the database knows them at this moment: a person who was switched off or got another role notices it at once. */
data class Caller(
    val id: Uuid,
    val worldId: Uuid,
    val role: Role,
    val departmentId: Uuid,
    val sessionId: Uuid,
    /** What the database had seen when it was asked who this is: equal snapshots see equal data. For KnownAnswers. */
    val snapshot: String = "",
) {
    /** What one may read: `where { SomeTable.worldId inList caller.worlds }`. */
    val worlds: List<Uuid> = listOf(COMPANY_WORLD, worldId).distinct()

    val isVisitor: Boolean get() = worldId != COMPANY_WORLD

    /** Before changing something that the caller may see: what belongs to the shared company stays as it is for all visitors. */
    fun mustOwn(world: Uuid) {
        if (world != worldId) refuse(ProblemCode.demo_shared)
    }

    fun hasRole(vararg roles: Role): Boolean = role in roles
}
