package masroof.service.admin

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import masroof.core.calendar.Dubai
import masroof.service.account.personRefs
import masroof.service.api.Activity
import masroof.service.api.ActivityGroup
import masroof.service.api.ActivityKind
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.Page
import masroof.service.api.PersonRef
import masroof.service.api.fils
import masroof.service.card.maySeeOfHolder
import masroof.service.db.ActivityTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PersonTable
import masroof.service.expense.ExpenseRows
import masroof.service.expense.Sight
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/** The filters of the list. What is null does not filter. */
data class ActivityFilter(
    val group: ActivityGroup? = null,
    val kind: ActivityKind? = null,
    val personId: Uuid? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
)

/** Reads what [ActivityLog] has written. */
class ActivityReader {
    /** Everything that happened, for finance and administrators. */
    fun list(
        tx: JdbcTransaction,
        viewer: Caller,
        filter: ActivityFilter,
        page: Int,
        limit: Int,
    ): Page<Activity> {
        val matching = ActivityTable.selectAll().where { mayBeTold(viewer) and conditions(filter) }
        val total = matching.copy().count().toInt()
        val rows =
            matching
                .newestFirst()
                .limit(limit)
                .offset((page - 1L) * limit)
                .toList()
        return Page(shown(tx, viewer, rows), page, limit, total)
    }

    /** What happened to the own things, for the home page: also what others and the program did with them. */
    fun mine(
        tx: JdbcTransaction,
        viewer: Caller,
        limit: Int,
    ): List<Activity> {
        val rows =
            ActivityTable
                .selectAll()
                .where { ActivityTable.ownerId eq viewer.id }
                .newestFirst()
                .limit(limit)
                .toList()
        return shown(tx, viewer, rows)
    }

    private fun Query.newestFirst(): Query = orderBy(ActivityTable.at to SortOrder.DESC, ActivityTable.id to SortOrder.DESC)

    /** That somebody has captured a receipt is their own business; once it is handed in, the line of the claim tells it. */
    private fun mayBeTold(viewer: Caller): Op<Boolean> =
        (ActivityTable.worldId inList viewer.worlds) and
            ((ActivityTable.kind neq ActivityKind.expense_created) or (ActivityTable.ownerId eq viewer.id))

    private fun conditions(filter: ActivityFilter): Op<Boolean> =
        listOfNotNull(
            filter.group?.let { ActivityTable.kind inList kindsOf(it) },
            filter.kind?.let { ActivityTable.kind eq it },
            filter.personId?.let {
                (ActivityTable.byId eq it) or (ActivityTable.byId.isNull() and (ActivityTable.ownerId eq it))
            },
            filter.from?.let { ActivityTable.at greaterEq Dubai.startOf(it) },
            filter.to?.let { ActivityTable.at less Dubai.startOf(it.plus(DatePeriod(days = 1))) },
        ).fold(Op.TRUE as Op<Boolean>) { one, other -> one and other }

    private fun shown(
        tx: JdbcTransaction,
        viewer: Caller,
        rows: List<ResultRow>,
    ): List<Activity> {
        val names = tx.personRefs(rows.mapNotNull { it[ActivityTable.byId] })
        val links = Links(viewer, rows.mapNotNull { it.link() })
        return rows.map { row -> row.activity(names, row.link()?.takeIf(links::opens)) }
    }

    private fun ResultRow.activity(
        names: Map<Uuid, PersonRef>,
        link: Link?,
    ) = Activity(
        id = this[ActivityTable.id],
        kind = this[ActivityTable.kind],
        at = this[ActivityTable.at],
        by = this[ActivityTable.byId]?.let(names::get),
        about = this[ActivityTable.about],
        link = link,
        amount = this[ActivityTable.amountFils]?.fils(),
    )

    private fun ResultRow.link(): Link? = this[ActivityTable.linkKind]?.let { Link(it, this[ActivityTable.linkId]!!) }

    /** Which links lead somewhere for this person. Things may be gone since, or belong to somebody who shows them to nobody. */
    private class Links(
        viewer: Caller,
        wanted: List<Link>,
    ) {
        private val ids = wanted.filter { it.kind in withId }.groupBy(Link::kind) { Uuid.parse(it.id) }
        private val sight = Sight(viewer.id, viewer.worldId, viewer.role)
        private val open: Map<LinkKind, Set<Uuid>> =
            mapOf(
                LinkKind.expense to
                    ExpenseRows.everything
                        .select(ExpenseTable.id)
                        .found(LinkKind.expense, ExpenseTable.id) { sight.expenses() },
                LinkKind.claim to
                    ClaimTable
                        .join(PersonTable, JoinType.INNER, ClaimTable.ownerId, PersonTable.id)
                        .select(ClaimTable.id)
                        .found(LinkKind.claim, ClaimTable.id) { sight.claims() },
                LinkKind.transaction to
                    CardTransactionTable
                        .join(PersonTable, JoinType.INNER, CardTransactionTable.holderId, PersonTable.id)
                        .select(CardTransactionTable.id)
                        .found(LinkKind.transaction, CardTransactionTable.id) { viewer.maySeeOfHolder() },
                LinkKind.payment to
                    PaymentBatchTable
                        .select(PaymentBatchTable.id)
                        .found(LinkKind.payment, PaymentBatchTable.id) { PaymentBatchTable.worldId inList viewer.worlds },
                LinkKind.person to
                    PersonTable
                        .select(PersonTable.id)
                        .found(LinkKind.person, PersonTable.id) { PersonTable.worldId inList viewer.worlds },
            )

        fun opens(link: Link): Boolean = link.kind !in withId || Uuid.parse(link.id) in open.getValue(link.kind)

        private fun Query.found(
            kind: LinkKind,
            id: Column<Uuid>,
            visible: () -> Op<Boolean>,
        ): Set<Uuid> {
            val asked = ids[kind] ?: return emptySet()
            return where { (id inList asked) and visible() }.map { it[id] }.toSet()
        }

        private companion object {
            /** Departments and rules are always there. */
            val withId = setOf(LinkKind.expense, LinkKind.claim, LinkKind.transaction, LinkKind.payment, LinkKind.person)
        }
    }

    internal companion object {
        /** Every kind belongs to exactly one group. */
        fun groupOf(kind: ActivityKind): ActivityGroup =
            when (kind) {
                ActivityKind.expense_created, ActivityKind.claim_submitted, ActivityKind.claim_withdrawn,
                ActivityKind.claim_approved, ActivityKind.claim_sent_back, ActivityKind.claim_rejected,
                ActivityKind.claim_commented,
                -> ActivityGroup.claims

                ActivityKind.card_paid, ActivityKind.card_matched, ActivityKind.card_unmatched, ActivityKind.card_private,
                ActivityKind.repayment_settled,
                -> ActivityGroup.cards

                ActivityKind.payment_created, ActivityKind.payment_paid, ActivityKind.payment_cancelled,
                ActivityKind.vat_decided, ActivityKind.budget_changed,
                -> ActivityGroup.money

                ActivityKind.rule_changed, ActivityKind.person_created, ActivityKind.person_changed -> ActivityGroup.settings
            }

        fun kindsOf(group: ActivityGroup): List<ActivityKind> = ActivityKind.entries.filter { groupOf(it) == group }
    }
}
