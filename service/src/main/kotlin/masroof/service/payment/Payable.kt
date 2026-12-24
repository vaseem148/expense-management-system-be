package masroof.service.payment

import masroof.core.LocalText
import masroof.core.claim.ClaimState
import masroof.service.api.ClaimRef
import masroof.service.api.Payable
import masroof.service.api.PayableClaim
import masroof.service.api.PayableList
import masroof.service.api.PersonRef
import masroof.service.api.ProblemCode
import masroof.service.api.fils
import masroof.service.claim.ClaimRows
import masroof.service.db.ClaimSumView
import masroof.service.db.ClaimTable
import masroof.service.db.PersonTable
import masroof.service.db.RepaymentOpenView
import masroof.service.db.RepaymentTable
import masroof.service.expense.Sight
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** An approved claim, with what its owner gets for it. */
internal data class ApprovedClaim(
    val claim: ClaimRef,
    val fils: Long,
)

/** A part of a private card payment that is kept back. `settles`: nothing of it is open after that. */
internal data class KeptBack(
    val repaymentId: Uuid,
    val fils: Long,
    val settles: Boolean,
)

/** What one person gets: the claims, and what is kept back of it. The list of what can be paid and a new batch are both made from this. */
internal class Due(
    val person: PersonRef,
    val worldId: Uuid,
    val iban: String?,
    val claims: List<ApprovedClaim>,
    open: List<Pair<Uuid, Long>>,
) {
    val gross: Long = claims.sumOf(ApprovedClaim::fils)

    /** The oldest debts first, and never more than the person gets. The rest is kept back the next time. */
    val keptBack: List<KeptBack> =
        buildList {
            var left = gross
            for ((repaymentId, owed) in open) {
                val part = minOf(left, owed)
                if (part <= 0) break
                add(KeptBack(repaymentId, part, settles = part == owed))
                left -= part
            }
        }

    val deducted: Long = keptBack.sumOf(KeptBack::fils)
    val net: Long = gross - deducted

    /** Why `me` cannot pay this person now. */
    fun problem(me: Sight): ProblemCode? =
        when {
            worldId != me.worldId -> ProblemCode.demo_shared
            person.id == me.personId -> ProblemCode.own_claim
            iban == null -> ProblemCode.iban_missing
            else -> null
        }
}

internal object Dues {
    private const val MOST_PEOPLE = 200
    private const val MOST_CLAIMS = 100

    /** Everybody with an approved claim that nobody has paid yet. Whoever can be paid comes first. */
    fun list(
        tx: JdbcTransaction,
        me: Sight,
    ): PayableList {
        val dues =
            of(tx, (ClaimTable.worldId inList me.worlds) and (ClaimTable.state eq ClaimState.approved), MOST_CLAIMS)
                .sortedWith(compareBy({ it.problem(me) != null }, { it.person.name.en }, { it.person.id.toString() }))
                .take(MOST_PEOPLE)
        return PayableList(
            items =
                dues.map { due ->
                    Payable(
                        person = due.person,
                        claims = due.claims.map { PayableClaim(it.claim, it.fils.fils()) },
                        gross = due.gross.fils(),
                        deducted = due.deducted.fils(),
                        net = due.net.fils(),
                        problem = due.problem(me),
                    )
                },
            total = dues.filter { it.problem(me) == null }.sumOf(Due::net).fils(),
        )
    }

    /** What the owners of these claims get for them. Only the list cuts at [mostOfOne]: a batch pays everything that it was told to pay. */
    fun of(
        tx: JdbcTransaction,
        which: Op<Boolean>,
        mostOfOne: Int = Int.MAX_VALUE,
    ): List<Due> {
        val rows =
            ClaimRows.everything
                .select(
                    listOf(
                        ClaimTable.id,
                        ClaimTable.number,
                        ClaimTable.title,
                        ClaimTable.state,
                        ClaimTable.ownerId,
                        ClaimTable.worldId,
                    ) +
                        listOf(
                            PersonTable.name,
                            PersonTable.nameAr,
                            PersonTable.departmentId,
                            PersonTable.iban,
                            ClaimSumView.payableFils,
                        ),
                ).where { which and (ClaimSumView.payableFils greater 0L) }
                .orderBy(ClaimTable.decidedAt to SortOrder.ASC, ClaimTable.id to SortOrder.ASC)
                .toList()
        val owed = openRepayments(rows.map { it[ClaimTable.ownerId] })
        return rows.groupBy { it[ClaimTable.ownerId] }.map { (ownerId, ofPerson) ->
            val first = ofPerson.first()
            Due(
                person =
                    PersonRef(
                        ownerId,
                        LocalText(first[PersonTable.name], first[PersonTable.nameAr]),
                        first[PersonTable.departmentId],
                    ),
                worldId = first[ClaimTable.worldId],
                iban = first[PersonTable.iban],
                claims =
                    ofPerson.take(mostOfOne).map {
                        ApprovedClaim(
                            ClaimRef(it[ClaimTable.id], it[ClaimTable.number], it[ClaimTable.title], it[ClaimTable.state]),
                            it[ClaimSumView.payableFils],
                        )
                    },
                open = owed[ownerId].orEmpty(),
            )
        }
    }

    private fun openRepayments(people: List<Uuid>): Map<Uuid, List<Pair<Uuid, Long>>> =
        if (people.isEmpty()) {
            emptyMap()
        } else {
            RepaymentOpenView
                .join(RepaymentTable, JoinType.INNER, RepaymentOpenView.repaymentId, RepaymentTable.id)
                .select(RepaymentOpenView.repaymentId, RepaymentOpenView.personId, RepaymentOpenView.openFils)
                .where { (RepaymentOpenView.personId inList people.distinct()) and (RepaymentOpenView.openFils greater 0L) }
                .orderBy(RepaymentTable.createdAt to SortOrder.ASC, RepaymentTable.id to SortOrder.ASC)
                .groupBy(
                    { it[RepaymentOpenView.personId] },
                    { it[RepaymentOpenView.repaymentId] to it[RepaymentOpenView.openFils] },
                )
        }
}
