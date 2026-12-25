package masroof.service.demo

import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimState
import masroof.core.demo.Replies
import masroof.core.demo.SmallWorld
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.service.admin.ActivityLog
import masroof.service.api.ActivityKind
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.NewClaim
import masroof.service.api.PaymentState
import masroof.service.api.ProblemCode
import masroof.service.card.BankLine
import masroof.service.card.CardFeed
import masroof.service.claim.Claims
import masroof.service.db.CardTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PaymentBatchTable
import masroof.service.expense.Sight
import masroof.service.http.ProblemException
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/**
 * What goes on in the world of a visitor who only looks: the card is used, a colleague hands something in, the oldest thing is taken from a table. Every
 * few minutes in the beginning, then more seldom; who comes back the next day finds something new as well.
 */
class VisitorLife(
    private val claims: Claims,
    private val colleagues: Colleagues,
    private val feed: CardFeed,
    private val bell: Bell,
    private val clock: Clock,
) {
    private enum class Scene { swipe, errand, table, bank }

    fun play(
        tx: JdbcTransaction,
        worldId: Uuid,
        number: Int,
    ) {
        val desk = Desks.of(tx, worldId)
        val (at, scene) = scenes.getOrNull(number) ?: return
        val visitor = desk.visitor ?: return
        val step = scenes.take(number).count { it.second == scene }
        when (scene) {
            Scene.swipe -> swipe(tx, worldId, visitor, step)
            Scene.errand -> errand(tx, desk, worldId, visitor, step)
            Scene.table -> takeTheOldest(tx, desk, worldId)
            Scene.bank -> bankHasPaid(tx, desk, worldId)
        }
        scenes.getOrNull(number + 1)?.let { (next, _) -> bell.sceneLater(worldId, number + 1, next - at) }
    }

    /** The bank reports a payment with the visitor's card, and the receipt is missing. */
    private fun swipe(
        tx: JdbcTransaction,
        worldId: Uuid,
        visitor: Sight,
        step: Int,
    ) {
        val card = CardTable.select(CardTable.id).where { CardTable.holderId eq visitor.personId }.firstOrNull() ?: return
        val swipe = worldNow(tx, worldId, visitor.role).swipe(step)
        val id = Uuid.generateV7()
        feed.record(
            tx,
            BankLine(
                id = id,
                cardId = card[CardTable.id],
                reference = "CB" + id.toHexString().takeLast(16).uppercase(),
                merchant = swipe.merchant,
                country = swipe.country,
                happenedOn = swipe.day,
                postedOn = null,
                amount = swipe.amount,
                billed = swipe.amount,
                fee = Money.zero(),
            ),
        )
    }

    /** Somebody of the team was out yesterday. An employee does not see what others hand in, so nobody bothers. */
    private fun errand(
        tx: JdbcTransaction,
        desk: Desks,
        worldId: Uuid,
        visitor: Sight,
        step: Int,
    ) {
        if (visitor.role == Role.employee) return
        val team = desk.people.filter { !desk.isVisitor(it.personId) && it.role in goesOut }
        if (team.isEmpty()) return
        val owner = team[step % team.size]
        val errand = worldNow(tx, worldId, visitor.role).errand(step, owner.role, owner.personId)
        BooksWriter(tx, worldId).expenses(errand.expenses)
        for (expense in errand.expenses) {
            ActivityLog.add(
                tx,
                worldId = worldId,
                kind = ActivityKind.expense_created,
                at = clock.now(),
                by = owner.personId,
                about = expense.facts.merchant,
                link = Link(LinkKind.expense, expense.facts.id.toString()),
                ownerId = owner.personId,
                amount = expense.facts.amountAed,
            )
        }
        val claimId = claims.create(tx, owner, NewClaim(errand.title, errand.expenses.map { it.facts.id })).id
        try {
            claims.decide(tx, owner.personId, claimId, ClaimAction.submit)
        } catch (refusal: ProblemException) {
            // Compared with what everybody usually spends the program may have a doubt. Then it wants a word.
            if (refusal.code != ProblemCode.justification_needed) throw refusal
            ExpenseTable.update({ ExpenseTable.id inList errand.expenses.map { it.facts.id } }) {
                it[justification] =
                    Replies.REASON
            }
            claims.decide(tx, owner.personId, claimId, ClaimAction.submit)
        }
    }

    /** Of all that waits for a colleague the oldest, but first what belongs to the visitor. */
    private fun takeTheOldest(
        tx: JdbcTransaction,
        desk: Desks,
        worldId: Uuid,
    ) {
        val waiting = listOf(ClaimState.submitted, ClaimState.finance_review)
        val queue =
            ClaimTable
                .select(ClaimTable.id, ClaimTable.ownerId)
                .where { (ClaimTable.worldId eq worldId) and (ClaimTable.state inList waiting) }
                .orderBy(ClaimTable.submittedAt)
                .toList()
                .sortedBy { !desk.isVisitor(it[ClaimTable.ownerId]) }
        for (claim in queue) if (colleagues.lookAt(tx, claim[ClaimTable.id])) return
    }

    /** The payments that were ready when the visitor came in. The visitor's own stay for them to do. */
    private fun bankHasPaid(
        tx: JdbcTransaction,
        desk: Desks,
        worldId: Uuid,
    ) {
        PaymentBatchTable
            .select(PaymentBatchTable.id, PaymentBatchTable.createdBy)
            .where { (PaymentBatchTable.worldId eq worldId) and (PaymentBatchTable.state eq PaymentState.ready) }
            .orderBy(PaymentBatchTable.createdAt to SortOrder.ASC, PaymentBatchTable.id to SortOrder.ASC)
            .toList()
            .filterNot { desk.isVisitor(it[PaymentBatchTable.createdBy]) }
            .forEach { colleagues.paid(tx, it[PaymentBatchTable.id]) }
    }

    private fun worldNow(
        tx: JdbcTransaction,
        worldId: Uuid,
        role: Role,
    ) = SmallWorld(worldId, role, clock.now(), tx.groundOf(worldId))

    companion object {
        /** A manager of the demo has nobody above, and finance has enough to do. */
        private val goesOut = setOf(Role.employee, Role.admin)

        /** So long after the arrival. */
        private val scenes: List<Pair<Duration, Scene>> =
            listOf(
                1.minutes to Scene.swipe,
                150.seconds to Scene.table,
                4.minutes to Scene.errand,
                6.minutes to Scene.table,
                8.minutes to Scene.bank,
                10.minutes to Scene.table,
                13.minutes to Scene.errand,
                17.minutes to Scene.table,
                22.minutes to Scene.swipe,
                28.minutes to Scene.errand,
                35.minutes to Scene.table,
                45.minutes to Scene.errand,
                60.minutes to Scene.table,
                90.minutes to Scene.swipe,
                2.hours to Scene.errand,
                3.hours to Scene.table,
                5.hours to Scene.errand,
                8.hours to Scene.swipe,
                20.hours to Scene.errand,
                21.hours to Scene.swipe,
                23.hours to Scene.table,
                26.hours to Scene.errand,
                29.hours to Scene.table,
                44.hours to Scene.errand,
            )

        val first: Duration = scenes.first().first
    }
}
