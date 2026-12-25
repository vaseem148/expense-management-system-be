package masroof.service.expense

import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimState
import masroof.core.expense.PaidWith
import masroof.core.rule.FindingCode
import masroof.service.api.ExpenseSummary
import masroof.service.api.Page
import masroof.service.api.SpendingScope
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.FindingTable
import masroof.service.db.PersonTable
import masroof.service.db.containsWords
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

enum class ExpenseSort { newest, oldest, highest }

/** The filters of the list. What is null does not filter. */
data class ExpenseFilter(
    val scope: SpendingScope = SpendingScope.mine,
    val claimed: Boolean? = null,
    val claimState: ClaimState? = null,
    val categoryId: Uuid? = null,
    val departmentId: Uuid? = null,
    val paidWith: PaidWith? = null,
    val paired: Boolean? = null,
    val finding: FindingCode? = null,
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val words: String? = null,
    val sort: ExpenseSort = ExpenseSort.newest,
)

internal object ExpenseList {
    fun page(
        tx: JdbcTransaction,
        viewer: Sight,
        filter: ExpenseFilter,
        page: Int,
        limit: Int,
    ): Page<ExpenseSummary> {
        val wanted = conditions(viewer, filter)
        // The number of all comes along with the page: a search through the whole company reads every line, and once is enough.
        val all = ExpenseTable.id.count().over()
        val rows =
            ExpenseRows.everything
                .select(ExpenseTable.id, all)
                .where { wanted }
                .orderBy(*order(filter.sort))
                .limit(limit)
                .offset((page - 1L) * limit)
                .map { it[ExpenseTable.id] to it[all] }
        // Behind the last page there is no line that could carry the number.
        val total =
            rows.firstOrNull()?.second ?: ExpenseRows.everything
                .select(ExpenseTable.id)
                .where { wanted }
                .count()
        return Page(ExpenseRows.summaries(tx, rows.map { it.first }), page, limit, total.toInt())
    }

    private fun conditions(
        viewer: Sight,
        filter: ExpenseFilter,
    ): Op<Boolean> =
        listOfNotNull(
            viewer.expensesOf(filter.scope),
            // Says nothing new, an expense lies in the world of its claim; but it leads past the expenses of all the other visitors.
            (ExpenseTable.worldId inList viewer.worlds).takeIf { filter.scope != SpendingScope.mine },
            filter.claimed?.let { if (it) ExpenseTable.claimId.isNotNull() else ExpenseTable.claimId.isNull() },
            filter.claimState?.let { ClaimTable.state eq it },
            filter.categoryId?.let { ExpenseTable.categoryId eq it },
            filter.departmentId?.let { ExpenseTable.departmentId eq it },
            filter.paidWith?.let { ExpenseTable.paidWith eq it },
            filter.paired?.let { paired ->
                (ExpenseTable.paidWith eq PaidWith.company_card) and
                    (if (paired) CardTransactionTable.id.isNotNull() else CardTransactionTable.id.isNull())
            },
            filter.finding?.let { code ->
                ExpenseTable.id inSubQuery FindingTable.select(FindingTable.expenseId).where { FindingTable.code eq code }
            },
            filter.from?.let { ExpenseTable.spentOn greaterEq it },
            filter.to?.let { ExpenseTable.spentOn lessEq it },
            filter.words?.let {
                containsWords(
                    it,
                    ExpenseTable.merchant,
                    ExpenseTable.purpose,
                    ExpenseTable.invoiceNumber,
                    ClaimTable.number,
                    ClaimTable.title,
                    PersonTable.name,
                    PersonTable.nameAr,
                )
            },
        ).reduce { one, other -> one and other }

    /** The id decides between equals, so that no line stands on two pages. */
    private fun order(sort: ExpenseSort) =
        when (sort) {
            ExpenseSort.newest -> arrayOf(ExpenseTable.spentOn to SortOrder.DESC, ExpenseTable.id to SortOrder.DESC)
            ExpenseSort.oldest -> arrayOf(ExpenseTable.spentOn to SortOrder.ASC, ExpenseTable.id to SortOrder.ASC)
            ExpenseSort.highest -> arrayOf(ExpenseTable.amountFils to SortOrder.DESC, ExpenseTable.id to SortOrder.DESC)
        }
}
