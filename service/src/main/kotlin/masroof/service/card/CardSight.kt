package masroof.service.card

import masroof.core.claim.ClaimState
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.rule.FindingCounts
import masroof.service.api.ExpenseSummary
import masroof.service.api.ProblemCode
import masroof.service.api.SpendingScope
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.http.refuse
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or

/*
 * Whose cards, card payments and repayments somebody sees: the own ones; a manager also those of the people who report to them; finance and
 * administrators all. The conditions expect the holder joined as PersonTable.
 */

internal val Caller.seesEverybody: Boolean get() = hasRole(Role.finance, Role.admin)

/** What this person may open at all. Anything else is not there for them. */
internal fun Caller.maySeeOfHolder(): Op<Boolean> =
    (PersonTable.worldId inList worlds) and
        when {
            seesEverybody -> Op.TRUE
            role == Role.manager -> (PersonTable.id eq id) or (PersonTable.managerId eq id)
            else -> PersonTable.id eq id
        }

/** What stands in a list that was asked for with this scope. */
internal fun Caller.holdersIn(scope: SpendingScope): Op<Boolean> =
    when (scope) {
        SpendingScope.mine -> {
            PersonTable.id eq id
        }

        SpendingScope.team -> {
            if (role != Role.manager) refuse(ProblemCode.forbidden)
            (PersonTable.managerId eq id) and (PersonTable.worldId inList worlds)
        }

        SpendingScope.company -> {
            if (!seesEverybody) refuse(ProblemCode.forbidden)
            PersonTable.worldId inList worlds
        }
    }

/**
 * Which expenses may be named beside a card payment. The holder sees all of them. Others see what was handed in, and what was paid with
 * the company's card: that payment they know already. What somebody has paid with their own money and not handed in is nobody's business.
 * Expects the expense and its claim joined as well.
 */
internal fun Caller.mayBeNamed(): Op<Boolean> =
    (CardTransactionTable.holderId eq id) or (ExpenseTable.paidWith eq PaidWith.company_card) or
        (ClaimTable.state neq ClaimState.draft)

/** The same for one row that has been read already. */
internal fun Caller.mayName(expense: ResultRow): Boolean =
    expense[ExpenseTable.ownerId] == id || expense[ExpenseTable.paidWith] == PaidWith.company_card ||
        (expense.getOrNull(ClaimTable.state) ?: ClaimState.draft) != ClaimState.draft

/** The expense beside a payment as this person may read it: of a draft that is not theirs only what the bank says as well. */
internal fun ExpenseSummary.seenBy(viewer: Caller): ExpenseSummary {
    val handedIn = claim != null && claim.state != ClaimState.draft
    return if (owner.id == viewer.id || handedIn) this else copy(claim = null, findings = FindingCounts(), receiptId = null)
}
