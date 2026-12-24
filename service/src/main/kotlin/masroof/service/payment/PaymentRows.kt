package masroof.service.payment

import masroof.core.LocalText
import masroof.service.account.personRefs
import masroof.service.api.ClaimRef
import masroof.service.api.Page
import masroof.service.api.Payment
import masroof.service.api.PaymentAction
import masroof.service.api.PaymentLine
import masroof.service.api.PaymentState
import masroof.service.api.PaymentSummary
import masroof.service.api.PersonRef
import masroof.service.api.fils
import masroof.service.db.ClaimTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PaymentClaimTable
import masroof.service.db.PaymentLineTable
import masroof.service.db.PersonTable
import masroof.service.expense.Sight
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/** One person of a batch, as it was written down when the batch was made. */
internal class Line(
    val person: PersonRef,
    val payee: String,
    val iban: String,
    val gross: Long,
    val deducted: Long,
) {
    val net: Long get() = gross - deducted
}

/** Payment batches as they lie in the database. */
internal object PaymentRows {
    fun row(
        me: Sight,
        id: Uuid,
    ): ResultRow? =
        PaymentBatchTable
            .selectAll()
            .where { (PaymentBatchTable.id eq id) and (PaymentBatchTable.worldId inList me.worlds) }
            .singleOrNull()

    fun page(
        tx: JdbcTransaction,
        me: Sight,
        state: PaymentState?,
        page: Int,
        limit: Int,
    ): Page<PaymentSummary> {
        val matching =
            PaymentBatchTable.selectAll().where {
                (PaymentBatchTable.worldId inList me.worlds) and
                    (if (state == null) Op.TRUE else PaymentBatchTable.state eq state)
            }
        val total = matching.copy().count().toInt()
        val rows =
            matching
                .orderBy(PaymentBatchTable.createdAt to SortOrder.DESC, PaymentBatchTable.id to SortOrder.DESC)
                .limit(limit)
                .offset((page - 1L) * limit)
                .toList()
        val makers = tx.personRefs(rows.map { it[PaymentBatchTable.createdBy] })
        val lines = lines(rows.map { it[PaymentBatchTable.id] })
        val items =
            rows.map { row ->
                val ofBatch = lines[row[PaymentBatchTable.id]].orEmpty()
                PaymentSummary(
                    id = row[PaymentBatchTable.id],
                    number = row[PaymentBatchTable.number],
                    state = row[PaymentBatchTable.state],
                    people = ofBatch.size,
                    total = ofBatch.sumOf(Line::net).fils(),
                    createdBy = makers.getValue(row[PaymentBatchTable.createdBy]),
                    createdAt = row[PaymentBatchTable.createdAt],
                    paidOn = row[PaymentBatchTable.paidOn],
                    version = row[PaymentBatchTable.version],
                )
            }
        return Page(items, page, limit, total)
    }

    fun detail(
        tx: JdbcTransaction,
        me: Sight,
        row: ResultRow,
    ): Payment {
        val id = row[PaymentBatchTable.id]
        val lines = lines(id)
        val claims = claims(id)
        return Payment(
            id = id,
            number = row[PaymentBatchTable.number],
            state = row[PaymentBatchTable.state],
            total = lines.sumOf(Line::net).fils(),
            lines =
                lines.map { line ->
                    PaymentLine(
                        person = line.person,
                        ibanEnd = line.iban.takeLast(SHOWN_DIGITS),
                        claims = claims[line.person.id].orEmpty(),
                        gross = line.gross.fils(),
                        deducted = line.deducted.fils(),
                        net = line.net.fils(),
                    )
                },
            createdBy = tx.personRefs(listOf(row[PaymentBatchTable.createdBy])).values.single(),
            createdAt = row[PaymentBatchTable.createdAt],
            paidOn = row[PaymentBatchTable.paidOn],
            cancelReason = row[PaymentBatchTable.cancelReason],
            actions =
                if (row[PaymentBatchTable.state] == PaymentState.ready && row[PaymentBatchTable.worldId] == me.worldId) {
                    listOf(PaymentAction.paid, PaymentAction.cancel)
                } else {
                    emptyList()
                },
            version = row[PaymentBatchTable.version],
        )
    }

    fun lines(batchId: Uuid): List<Line> = lines(listOf(batchId))[batchId].orEmpty()

    private fun lines(batches: List<Uuid>): Map<Uuid, List<Line>> =
        if (batches.isEmpty()) {
            emptyMap()
        } else {
            PaymentLineTable
                .join(PersonTable, JoinType.INNER, PaymentLineTable.personId, PersonTable.id)
                .select(PaymentLineTable.columns + listOf(PersonTable.name, PersonTable.nameAr, PersonTable.departmentId))
                .where { PaymentLineTable.batchId inList batches }
                .orderBy(PaymentLineTable.payee to SortOrder.ASC, PaymentLineTable.personId to SortOrder.ASC)
                .groupBy({ it[PaymentLineTable.batchId] }) {
                    Line(
                        person =
                            PersonRef(
                                it[PaymentLineTable.personId],
                                LocalText(it[PersonTable.name], it[PersonTable.nameAr]),
                                it[PersonTable.departmentId],
                            ),
                        payee = it[PaymentLineTable.payee],
                        iban = it[PaymentLineTable.iban],
                        gross = it[PaymentLineTable.grossFils],
                        deducted = it[PaymentLineTable.deductedFils],
                    )
                }
        }

    fun claims(batchId: Uuid): Map<Uuid, List<ClaimRef>> =
        PaymentClaimTable
            .join(ClaimTable, JoinType.INNER, PaymentClaimTable.claimId, ClaimTable.id)
            .select(PaymentClaimTable.personId, ClaimTable.id, ClaimTable.number, ClaimTable.title, ClaimTable.state)
            .where { PaymentClaimTable.batchId eq batchId }
            .orderBy(ClaimTable.number to SortOrder.ASC)
            .groupBy({ it[PaymentClaimTable.personId] }) {
                ClaimRef(it[ClaimTable.id], it[ClaimTable.number], it[ClaimTable.title], it[ClaimTable.state])
            }

    private const val SHOWN_DIGITS = 4
}
