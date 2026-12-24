package masroof.service.claim

import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import masroof.core.calendar.Dubai
import masroof.core.claim.ClaimState
import masroof.service.api.ClaimSummary
import masroof.service.api.Page
import masroof.service.api.SpendingScope
import masroof.service.db.ClaimTable
import masroof.service.db.PersonTable
import masroof.service.db.containsWords
import masroof.service.expense.Sight
import org.jetbrains.exposed.v1.core.Coalesce
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** The filters of the list. What is null does not filter. */
data class ClaimFilter(
    val scope: SpendingScope = SpendingScope.mine,
    val state: ClaimState? = null,
    val departmentId: Uuid? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val words: String? = null,
)

internal object ClaimList {
    /**
     * The moment by which claims are sorted and looked for: when it was handed in, or for one that was not, when it was begun. So a claim
     * that was collected for months stands where the others expect it.
     */
    private val since = Coalesce(ClaimTable.submittedAt, ClaimTable.createdAt)

    fun page(
        viewer: Sight,
        filter: ClaimFilter,
        page: Int,
        limit: Int,
    ): Page<ClaimSummary> {
        val matching = ClaimRows.everything.select(ClaimTable.id).where { conditions(viewer, filter) }
        val total = matching.copy().count().toInt()
        val ids =
            matching
                .orderBy(since to SortOrder.DESC, ClaimTable.id to SortOrder.DESC)
                .limit(limit)
                .offset((page - 1L) * limit)
                .map { it[ClaimTable.id] }
        return Page(ClaimRows.summaries(ids), page, limit, total)
    }

    private fun conditions(
        viewer: Sight,
        filter: ClaimFilter,
    ): Op<Boolean> =
        listOfNotNull(
            viewer.claimsOf(filter.scope),
            filter.state?.let { ClaimTable.state eq it },
            filter.departmentId?.let { PersonTable.departmentId eq it },
            filter.from?.let { since greaterEq Dubai.startOf(it) },
            filter.to?.let { since less Dubai.startOf(it.plus(1, kotlinx.datetime.DateTimeUnit.DAY)) },
            filter.words?.let { containsWords(it, ClaimTable.number, ClaimTable.title, PersonTable.name, PersonTable.nameAr) },
        ).reduce { one, other -> one and other }
}
