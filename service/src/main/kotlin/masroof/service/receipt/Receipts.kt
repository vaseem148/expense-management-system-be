package masroof.service.receipt

import masroof.service.api.DuplicateReceipt
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.ReadingEngine
import masroof.service.api.ReadingState
import masroof.service.api.Receipt
import masroof.service.api.SampleId
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.db.lockPeople
import masroof.service.expense.Sight
import masroof.service.expense.samePicture
import masroof.service.files.ReceiptFile
import masroof.service.http.invalid
import masroof.service.http.refuse
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** A file that has been checked and stored, before its receipt exists. */
class StoredReceipt(
    val file: ReceiptFile,
    val fileKey: String,
    val sample: SampleId? = null,
)

/** A receipt that was asked for, and whether it is new. */
data class Added(
    val receipt: Receipt,
    val isNew: Boolean,
)

/** What people do with receipts. Every function runs inside of a transaction of its caller. */
class Receipts(
    private val clock: Clock,
) {
    /**
     * The receipt with this id if the person has it already: the device sends a photo again when it did not hear the answer. The id of
     * somebody else is refused.
     */
    fun known(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): Receipt? {
        val row = row(tx, id) ?: return null
        if (row[ReceiptTable.ownerId] != me.personId) invalid("id", FieldProblemCode.not_allowed)
        return shown(tx, me, row)
    }

    /** Adds a receipt and puts it into the queue. When it is there already, the files of [stored] belong to nobody and have to go. */
    fun add(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
        capturedAt: Instant,
        stored: StoredReceipt,
    ): Added {
        tx.lockPeople(listOf(me.personId))
        known(tx, me, id)?.let { return Added(it, isNew = false) }
        val now = clock.now()
        val file = stored.file
        val inserted =
            ReceiptTable.insertIgnore {
                it[ReceiptTable.id] = id
                it[worldId] = me.worldId
                it[ownerId] = me.personId
                it[state] = ReadingState.waiting
                it[mediaType] = file.type.mediaType
                it[sizeBytes] = file.pdf?.size ?: file.large.size
                it[width] = file.width
                it[height] = file.height
                it[pages] = file.pages
                it[sample] = stored.sample?.wire
                it[sha256] = file.sha256
                it[pictureHash] = file.pictureHash
                it[fileKey] = stored.fileKey
                it[queuedAt] = now
                // The clock of a phone may be wrong; a photo from tomorrow does not exist.
                it[ReceiptTable.capturedAt] = minOf(capturedAt, now)
                it[createdAt] = now
            }
        // Somebody else took this id a moment ago.
        if (inserted.insertedCount == 0) invalid("id", FieldProblemCode.not_allowed)
        return Added(shown(tx, me, row(tx, id)!!), isNew = true)
    }

    fun get(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): Receipt = shown(tx, me, visible(tx, me, id))

    /** The row of a receipt that this person may look at, for its picture. */
    fun visible(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): ResultRow =
        ReceiptTable
            .join(PersonTable, JoinType.INNER, ReceiptTable.ownerId, PersonTable.id)
            .join(ExpenseTable, JoinType.LEFT, ReceiptTable.expenseId, ExpenseTable.id)
            .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)
            .select(ReceiptTable.columns)
            .where { (ReceiptTable.id eq id) and ((ReceiptTable.ownerId eq me.personId) or me.handedInByOthers()) }
            .singleOrNull() ?: refuse(ProblemCode.not_found)

    /** Throws a receipt away that belongs to no expense, and gives the key of its files. */
    fun delete(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): String? {
        tx.lockPeople(listOf(me.personId))
        val row = mine(tx, me, id)
        if (row[ReceiptTable.expenseId] != null) refuse(ProblemCode.receipt_in_use)
        ReceiptTable.deleteWhere { ReceiptTable.id eq id }
        return row[ReceiptTable.fileKey]
    }

    /** Puts a receipt back into the queue. One that waits, that is being read, or that Claude has read stays as it is. */
    fun readAgain(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): Receipt {
        tx.lockPeople(listOf(me.personId))
        val row = mine(tx, me, id)
        val again =
            when (row[ReceiptTable.state]) {
                ReadingState.failed -> true
                ReadingState.done -> row[ReceiptTable.reading]?.engine != ReadingEngine.claude
                ReadingState.waiting, ReadingState.reading -> false
            }
        if (again) {
            ReceiptTable.update({
                (ReceiptTable.id eq id) and
                    (ReceiptTable.state inList listOf(ReadingState.failed, ReadingState.done))
            }) {
                it[state] = ReadingState.waiting
                it[reading] = null
                it[attempts] = 0
                it[queuedAt] = clock.now()
            }
        }
        return shown(tx, me, row(tx, id)!!)
    }

    /** Only the owner changes a receipt. Others hear that it is not theirs, but only when they may see it at all. */
    private fun mine(
        tx: JdbcTransaction,
        me: Sight,
        id: Uuid,
    ): ResultRow {
        val row = visible(tx, me, id)
        if (row[ReceiptTable.worldId] != me.worldId) refuse(ProblemCode.demo_shared)
        if (row[ReceiptTable.ownerId] != me.personId) refuse(ProblemCode.forbidden)
        return row
    }

    private fun row(
        @Suppress("UNUSED_PARAMETER") tx: JdbcTransaction,
        id: Uuid,
    ): ResultRow? =
        ReceiptTable
            .select(ReceiptTable.columns)
            .where { ReceiptTable.id eq id }
            .singleOrNull()

    private fun shown(
        tx: JdbcTransaction,
        me: Sight,
        row: ResultRow,
    ) = Receipt(
        id = row[ReceiptTable.id],
        state = row[ReceiptTable.state],
        mediaType = row[ReceiptTable.mediaType],
        pages = row[ReceiptTable.pages],
        width = row[ReceiptTable.width],
        height = row[ReceiptTable.height],
        sample = row[ReceiptTable.sample]?.let(SampleId::of),
        capturedAt = row[ReceiptTable.capturedAt],
        expenseId = row[ReceiptTable.expenseId],
        // Others learn about it from the rules, which look at everybody's receipts.
        duplicateOf = if (row[ReceiptTable.ownerId] == me.personId) duplicateOf(tx, row) else null,
        reading = row[ReceiptTable.reading],
    )

    /** An earlier receipt of the same person with the same file or the same picture; one that became an expense says the most. */
    private fun duplicateOf(
        @Suppress("UNUSED_PARAMETER") tx: JdbcTransaction,
        row: ResultRow,
    ): DuplicateReceipt? {
        val hash = row[ReceiptTable.sha256] ?: return null
        val picture = row[ReceiptTable.pictureHash]
        val sameFile = ReceiptTable.sha256 eq hash
        return ReceiptTable
            .select(ReceiptTable.id, ReceiptTable.expenseId)
            .where {
                (ReceiptTable.ownerId eq row[ReceiptTable.ownerId]) and (ReceiptTable.id neq row[ReceiptTable.id]) and
                    (ReceiptTable.createdAt less row[ReceiptTable.createdAt]) and
                    (if (picture == null) sameFile else sameFile or samePicture(picture))
            }.orderBy(ReceiptTable.expenseId to SortOrder.ASC_NULLS_LAST, ReceiptTable.createdAt to SortOrder.ASC)
            .limit(1)
            .singleOrNull()
            ?.let { DuplicateReceipt(it[ReceiptTable.id], it[ReceiptTable.expenseId]) }
    }
}
