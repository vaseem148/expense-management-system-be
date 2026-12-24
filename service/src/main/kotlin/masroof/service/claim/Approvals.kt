package masroof.service.claim

import masroof.core.claim.ApprovalStep
import masroof.core.claim.ClaimState
import masroof.core.expense.Role
import masroof.core.rule.Severity
import masroof.service.account.personRefs
import masroof.service.api.Approval
import masroof.service.api.ApprovalPage
import masroof.service.api.HomeApprovals
import masroof.service.api.Permission
import masroof.service.api.Tally
import masroof.service.api.fils
import masroof.service.db.ClaimSumView
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.expense.Sight
import masroof.service.expense.findings
import masroof.service.session.MeReader
import masroof.service.session.leadsSomebody
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.min
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.not
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.sum
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** The claims that wait for the decision of one person: the inbox, and the numbers about it. */
internal object Approvals {
    /**
     * Exactly the claims that this person may decide now; `ClaimFlow` says the same about one claim, and a test holds both against each other.
     * Claims of the shared company are not here: a visitor may look at them but not decide.
     */
    private fun waitFor(me: Sight): Op<Boolean> {
        val forManager = (ClaimTable.state eq ClaimState.submitted) and (PersonTable.managerId eq me.personId)
        val forFinance =
            (
                (ClaimTable.state eq ClaimState.finance_review) or
                    ((ClaimTable.state eq ClaimState.submitted) and PersonTable.managerId.isNull())
            ) and (ClaimTable.managerBy.isNull() or (ClaimTable.managerBy neq me.personId))
        return (ClaimTable.worldId eq me.worldId) and (ClaimTable.ownerId neq me.personId) and
            (if (me.role == Role.finance) forManager or forFinance else forManager)
    }

    /** Nothing in it that a rule stops or warns of: these can be approved together. */
    private fun isClean(): Op<Boolean> = (ClaimSumView.stops eq 0) and (ClaimSumView.warns eq 0)

    fun page(
        tx: JdbcTransaction,
        me: Sight,
        clean: Boolean?,
        page: Int,
        limit: Int,
    ): ApprovalPage {
        val wanted =
            when (clean) {
                null -> waitFor(me)
                true -> waitFor(me) and isClean()
                false -> waitFor(me) and not(isClean())
            }
        val matching = ClaimRows.everything.select(ClaimTable.id, ClaimTable.managerBy, PersonTable.managerId).where { wanted }
        val total = matching.copy().count().toInt()
        val rows =
            matching
                .orderBy(ClaimTable.submittedAt to SortOrder.ASC, ClaimTable.id to SortOrder.ASC)
                .limit(limit)
                .offset((page - 1L) * limit)
                .associateBy { it[ClaimTable.id] }
        val people = tx.personRefs(rows.values.mapNotNull { it[ClaimTable.managerBy] })
        val expenses =
            ExpenseTable
                .select(ExpenseTable.id, ExpenseTable.claimId, ExpenseTable.categoryId, ExpenseTable.amountFils)
                .where { ExpenseTable.claimId inList rows.keys }
                .orderBy(ExpenseTable.spentOn to SortOrder.ASC, ExpenseTable.id to SortOrder.ASC)
                .groupBy { it[ExpenseTable.claimId]!! }
        val findings = tx.findings(expenses.values.flatten().map { it[ExpenseTable.id] })
        val items =
            ClaimRows.summaries(rows.keys).map { claim ->
                val row = rows.getValue(claim.id)
                val lines = expenses[claim.id].orEmpty()
                val notable =
                    lines
                        .flatMap { findings[it[ExpenseTable.id]].orEmpty() }
                        .filter { it.severity != Severity.inform }
                        .sortedBy { it.severity != Severity.stop }
                        .take(MOST_NOTABLE)
                Approval(
                    claim = claim,
                    step =
                        if (claim.state == ClaimState.finance_review ||
                            row[PersonTable.managerId] == null
                        ) {
                            ApprovalStep.finance
                        } else {
                            ApprovalStep.manager
                        },
                    managerBy = row[ClaimTable.managerBy]?.let(people::get),
                    clean = claim.findings.isClean,
                    notable = me.mayRead(tx, notable),
                    categories = largestFirst(lines),
                )
            }
        return ApprovalPage(items, page, limit, total, tally(waitFor(me) and isClean()))
    }

    private fun largestFirst(expenses: List<ResultRow>): List<Uuid> =
        expenses
            .filter { it[ExpenseTable.categoryId] != null }
            .groupBy({ it[ExpenseTable.categoryId]!! }, { it[ExpenseTable.amountFils] })
            .entries
            .sortedByDescending { it.value.sum() }
            .map { it.key }
            .take(MOST_CATEGORIES)

    /** For the start page; null for somebody who decides about nothing. */
    fun numbers(me: Sight): HomeApprovals? {
        if (Permission.approve !in MeReader.permissionsOf(me.role, leadsSomebody(me.personId))) return null
        val oldest = ClaimTable.submittedAt.min()
        return HomeApprovals(
            waiting = tally(waitFor(me)),
            clean = tally(waitFor(me) and isClean()),
            oldest =
                ClaimRows.everything
                    .select(oldest)
                    .where { waitFor(me) }
                    .single()[oldest],
        )
    }

    private fun tally(which: Op<Boolean>): Tally {
        val count = ClaimTable.id.count()
        val sum = ClaimSumView.totalFils.sum()
        val row =
            ClaimRows.everything
                .select(count, sum)
                .where { which }
                .single()
        return Tally(row[count].toInt(), (row[sum] ?: 0L).fils())
    }

    private const val MOST_NOTABLE = 3
    private const val MOST_CATEGORIES = 15
}
