package masroof.service.vat

import masroof.core.calendar.Dubai
import masroof.core.calendar.Quarter
import masroof.core.claim.ClaimState
import masroof.core.vat.VatStatus
import masroof.service.api.Expense
import masroof.service.api.QuarterList
import masroof.service.api.QuarterSums
import masroof.service.api.Tally
import masroof.service.api.VatCategory
import masroof.service.api.VatLine
import masroof.service.api.VatReport
import masroof.service.api.fils
import masroof.service.csv.Cell
import masroof.service.csv.Csv
import masroof.service.db.CategoryTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.db.containsWords
import masroof.service.db.ownFirst
import masroof.service.expense.ExpenseRows
import masroof.service.expense.Sight
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** The filters of the lines. What is null does not filter; the sums never depend on them. */
data class VatFilter(
    val status: VatStatus? = null,
    val categoryId: Uuid? = null,
    val words: String? = null,
)

/**
 * The VAT that the company can reclaim, quarter by quarter. A line is an approved expense whose receipt carries VAT or should; which VAT comes back,
 * and why, was judged when the expense was saved. All numbers are sums of these lines and of nothing else.
 */
class VatReports(
    private val clock: Clock,
) {
    /** The running quarter first, then back to the first one with a line, at most eight. */
    fun quarters(viewer: Caller): QuarterList {
        val all =
            generateSequence(Quarter.of(Dubai.today(clock)), Quarter::previous)
                .take(MOST_QUARTERS)
                .map {
                    sums(viewer, it)
                }.toList()
        val first = all.indexOfLast { it.lines > 0 }.coerceAtLeast(0)
        return QuarterList(all.take(first + 1))
    }

    fun report(
        tx: JdbcTransaction,
        viewer: Caller,
        quarter: Quarter,
        filter: VatFilter,
        page: Int,
        limit: Int,
    ): VatReport {
        val groups = groups(viewer, quarter)
        val matching =
            lines
                .select(
                    ExpenseTable.id,
                    ExpenseTable.worldId,
                ).where { isLine(viewer, quarter) and filter.condition() }
        val total = matching.copy().count().toInt()
        val toDecide = listOf(ownFirst(ExpenseTable.worldId, viewer.worldId)).filter { filter.status == VatStatus.review }
        val newestFirst = listOf(ExpenseTable.spentOn to SortOrder.DESC, ExpenseTable.id to SortOrder.DESC)
        val worlds =
            matching
                .orderBy(*(toDecide + newestFirst).toTypedArray())
                .limit(limit)
                .offset((page - 1L) * limit)
                .associate { it[ExpenseTable.id] to it[ExpenseTable.worldId] }
        return VatReport(
            sums = sums(quarter, groups),
            categories =
                groups
                    .groupBy(Group::categoryId)
                    .map { (category, its) ->
                        val reclaimed = its.sumOf(Group::reclaimed)
                        VatCategory(category, reclaimed.fils(), (its.sumOf(Group::vat) - reclaimed).fils())
                    }.sortedByDescending { it.reclaimed.amount },
            items = expenses(tx, viewer, worlds.keys).map { it.line(isShared = worlds.getValue(it.id) != viewer.worldId) },
            page = page,
            limit = limit,
            total = total,
        )
    }

    /** All lines of the quarter as a file, the oldest first, as somebody files them. */
    fun csv(
        tx: JdbcTransaction,
        viewer: Caller,
        quarter: Quarter,
    ): Csv {
        val names = CategoryTable.selectAll().associate { it[CategoryTable.id] to it[CategoryTable.name] }
        val ids =
            lines
                .select(ExpenseTable.id)
                .where { isLine(viewer, quarter) }
                .orderBy(ExpenseTable.spentOn to SortOrder.ASC, ExpenseTable.id to SortOrder.ASC)
                .map { it[ExpenseTable.id] }
        val csv = Csv(*HEADER)
        ids.chunked(ROWS_AT_ONCE).forEach { some ->
            expenses(tx, viewer, some).forEach { expense ->
                val line = expense.line(isShared = false)
                csv.row(
                    Cell.day(line.spentOn),
                    Cell.text(line.supplier),
                    Cell.text(line.invoice.trn),
                    Cell.text(line.invoice.number),
                    Cell.text(line.invoice.kind.name),
                    Cell.text(names[line.categoryId]),
                    Cell.text(line.owner.name.en),
                    Cell.text(line.claimNumber),
                    Cell.amount(line.net),
                    Cell.amount(line.vat.onReceipt),
                    Cell.amount(line.vat.reclaimed),
                    Cell.text(line.vat.status.name),
                    Cell.text(
                        line.vat.reasons.joinToString(
                            "; ",
                        ) { reason -> listOfNotNull(reason.code.name, reason.article).joinToString(" ") },
                    ),
                )
            }
        }
        return csv
    }

    /** The sums of one quarter, for the home page as well. */
    fun sums(
        viewer: Caller,
        quarter: Quarter,
    ): QuarterSums = sums(quarter, groups(viewer, quarter))

    private fun sums(
        quarter: Quarter,
        groups: List<Group>,
    ): QuarterSums {
        fun tally(
            status: VatStatus,
            of: (Group) -> Long,
        ) = groups.filter { it.status == status }.let { its -> Tally(its.sumOf(Group::count), its.sumOf(of).fils()) }
        return QuarterSums(
            quarter = quarter.toString(),
            startsOn = quarter.startsOn,
            endsOn = quarter.endsOn,
            running = Dubai.today(clock) in quarter,
            lines = groups.sumOf(Group::count),
            reclaimed = tally(VatStatus.recoverable, Group::reclaimed),
            blocked = tally(VatStatus.blocked, Group::vat),
            evidenceMissing = tally(VatStatus.evidence_missing, Group::vat),
            review = tally(VatStatus.review, Group::vat),
        )
    }

    private class Group(
        val status: VatStatus,
        val categoryId: Uuid,
        val count: Int,
        val vat: Long,
        val reclaimed: Long,
    )

    private fun groups(
        viewer: Caller,
        quarter: Quarter,
    ): List<Group> {
        val count = ExpenseTable.id.count()
        val vat = ExpenseTable.vatFils.sum()
        val reclaimed = ExpenseTable.reclaimedFils.sum()
        return lines
            .select(ExpenseTable.vatStatus, ExpenseTable.categoryId, count, vat, reclaimed)
            .where { isLine(viewer, quarter) }
            .groupBy(ExpenseTable.vatStatus, ExpenseTable.categoryId)
            .map {
                Group(
                    it[ExpenseTable.vatStatus],
                    it[ExpenseTable.categoryId]!!,
                    it[count].toInt(),
                    it[vat] ?: 0,
                    it[reclaimed] ?: 0,
                )
            }
    }

    /** The one definition of a line of this report. */
    private fun isLine(
        viewer: Caller,
        quarter: Quarter,
    ): Op<Boolean> =
        (ExpenseTable.worldId inList viewer.worlds) and (ClaimTable.state inList approved) and
            (ExpenseTable.spentOn greaterEq quarter.startsOn) and (ExpenseTable.spentOn lessEq quarter.endsOn) and
            (ExpenseTable.vatStatus neq VatStatus.no_vat)

    private fun VatFilter.condition(): Op<Boolean> =
        listOfNotNull(
            status?.let { ExpenseTable.vatStatus eq it },
            categoryId?.let { ExpenseTable.categoryId eq it },
            words?.let {
                containsWords(
                    it,
                    ExpenseTable.merchant,
                    ExpenseTable.invoiceNumber,
                    ClaimTable.number,
                    PersonTable.name,
                    PersonTable.nameAr,
                )
            },
        ).fold(Op.TRUE as Op<Boolean>) { one, other -> one and other }

    private fun expenses(
        tx: JdbcTransaction,
        viewer: Caller,
        ids: Collection<Uuid>,
    ): List<Expense> = ExpenseRows.details(tx, ids, Sight(viewer.id, viewer.worldId, viewer.role))

    private fun Expense.line(isShared: Boolean) =
        VatLine(
            expenseId = id,
            claimNumber = claim!!.number!!,
            owner = owner,
            supplier = merchant,
            spentOn = spentOn,
            // Without a category nobody can hand anything in.
            categoryId = categoryId!!,
            invoice = invoice,
            net = amountAed - vat.onReceipt,
            vat = vat,
            receiptId = receiptId,
            demoShared = isShared,
            version = version,
        )

    companion object {
        private const val MOST_QUARTERS = 8
        private const val ROWS_AT_ONCE = 200

        private val approved = ClaimState.entries.filter(ClaimState::isApproved)

        private val lines =
            ExpenseTable
                .join(ClaimTable, JoinType.INNER, ExpenseTable.claimId, ClaimTable.id)
                .join(PersonTable, JoinType.INNER, ExpenseTable.ownerId, PersonTable.id)

        private val HEADER =
            arrayOf(
                "Date",
                "Supplier",
                "Supplier TRN",
                "Invoice",
                "Invoice Kind",
                "Category",
                "Employee",
                "Claim",
                "Net AED",
                "VAT AED",
                "Reclaimed AED",
                "Status",
                "Reasons",
            )
    }
}
