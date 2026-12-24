package masroof.service.expense

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import masroof.core.claim.ClaimState
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.PictureHash
import masroof.core.money.Money
import masroof.core.rule.CardPaymentFacts
import masroof.core.rule.Elsewhere
import masroof.core.rule.Spread
import masroof.core.rule.Usual
import masroof.service.api.TransactionState
import masroof.service.api.fils
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.ReceiptTable
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.QueryBuilder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.append
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/**
 * Looks up what the rules want to know from outside of a claim ([Elsewhere]). The engine decides what it means; here it is only made sure
 * that nothing is missing. Too much does no harm, so the conditions are a little wider than the rules.
 *
 * It is looked up once for everything that is checked together, however many claims that are, and cut to size for each of them.
 */
internal class Surroundings(
    private val tx: JdbcTransaction,
    private val ownerId: Uuid,
    /** The company and the own world. What other visitors do is no evidence. */
    private val worlds: List<Uuid>,
    private val checked: List<ExpenseFacts>,
    since: LocalDate,
    asOf: LocalDate,
) {
    private val ids = checked.map(ExpenseFacts::id)
    private val expenses = checked + ExpenseRows.facts(tx, own(since) + ofOthers(since))
    private val payments = payments(since)
    private val prices = prices(asOf)

    /** What lies around one claim (or one loose expense): everything else. */
    fun of(claim: List<ExpenseFacts>): Elsewhere {
        val inside = claim.map(ExpenseFacts::id).toSet()
        val usual =
            claim.mapNotNull { it.category?.id }.distinct().associateWith { category ->
                val outside = prices[category].orEmpty().filter { it.expenseId !in inside }
                Usual(
                    person = Spread.of(outside.filter(Price::mine).map(Price::perUnit)),
                    company = Spread.of(outside.filter(Price::handedIn).map(Price::perUnit)),
                )
            }
        return Elsewhere(expenses.filter { it.id !in inside }, payments, usual)
    }

    /** Everything else of this person since that day, and the same file however old it is. */
    private fun own(since: LocalDate): List<Uuid> =
        withReceipts
            .select(ExpenseTable.id)
            .where {
                (ExpenseTable.ownerId eq ownerId) and (ExpenseTable.id notInList ids) and
                    ((ExpenseTable.spentOn greaterEq since) or sameFile())
            }.ids()

    /** What other people have handed in and what carries the same evidence: the file, the picture or the number of the invoice. */
    private fun ofOthers(since: LocalDate): List<Uuid> {
        val pictures = checked.mapNotNull { it.receipt?.pictureHash }.distinct()
        val numbers = checked.map { comparable(it.invoice.number) }.filter { it.length >= SHORTEST_NUMBER }.distinct()
        val evidence =
            buildList {
                if (checked.any { it.receipt?.fileHash != null }) add(sameFile())
                if (pictures.isNotEmpty()) {
                    add((ExpenseTable.spentOn greaterEq since) and pictures.map(::samePicture).reduce(Op<Boolean>::or))
                }
                if (numbers.isNotEmpty()) add(nearInTime() and sameNumber(numbers))
            }
        if (evidence.isEmpty()) return emptyList()
        return withReceipts
            .join(ClaimTable, JoinType.INNER, ExpenseTable.claimId, ClaimTable.id)
            .select(ExpenseTable.id)
            .where {
                (ExpenseTable.ownerId neq ownerId) and (ExpenseTable.worldId inList worlds) and
                    (ClaimTable.state neq ClaimState.draft) and
                    evidence.reduce(Op<Boolean>::or)
            }.limit(MOST_WITNESSES)
            .ids()
    }

    private fun sameFile(): Op<Boolean> {
        val files = checked.mapNotNull { it.receipt?.fileHash }.distinct().map(String::hexToByteArray)
        return if (files.isEmpty()) Op.FALSE else ReceiptTable.sha256 inList files
    }

    /** The rule compares numbers of one supplier within a week. */
    private fun nearInTime(): Op<Boolean> =
        ExpenseTable.spentOn.between(
            checked.minOf(ExpenseFacts::spentOn).minus(1, DateTimeUnit.WEEK),
            checked.maxOf(ExpenseFacts::spentOn).plus(1, DateTimeUnit.WEEK),
        )

    private fun payments(since: LocalDate): List<CardPaymentFacts> =
        CardTransactionTable
            .selectAll()
            .where { (CardTransactionTable.holderId eq ownerId) and (CardTransactionTable.happenedOn greaterEq since) }
            .map { row ->
                CardPaymentFacts(
                    id = row[CardTransactionTable.id],
                    holderId = row[CardTransactionTable.holderId],
                    merchant = row[CardTransactionTable.merchant],
                    happenedOn = row[CardTransactionTable.happenedOn],
                    amount = Money(row[CardTransactionTable.amountMinor], row[CardTransactionTable.currency]),
                    billed = row[CardTransactionTable.billedFils].fils(),
                    expenseId = row[CardTransactionTable.expenseId],
                    isPrivate = row[CardTransactionTable.state] == TransactionState.private,
                )
            }

    private class Price(
        val expenseId: Uuid,
        /** For one night, one person: what the rules compare. */
        val perUnit: Long,
        val mine: Boolean,
        val handedIn: Boolean,
    )

    /** What these kinds of expense cost in the twelve months before: this person, and everybody who has handed something in. */
    private fun prices(asOf: LocalDate): Map<Uuid, List<Price>> {
        val categories = checked.mapNotNull { it.category?.id }.distinct()
        if (categories.isEmpty()) return emptyMap()
        val handedIn = ClaimTable.state.isNotNull() and (ClaimTable.state neq ClaimState.draft)
        return ExpenseTable
            .join(ClaimTable, JoinType.LEFT, ExpenseTable.claimId, ClaimTable.id)
            .select(
                ExpenseTable.id,
                ExpenseTable.categoryId,
                ExpenseTable.ownerId,
                ExpenseTable.amountFils,
                ExpenseTable.units,
                handedIn,
            ).where {
                (ExpenseTable.categoryId inList categories) and (ExpenseTable.worldId inList worlds) and
                    (ExpenseTable.spentOn greaterEq asOf.minus(1, DateTimeUnit.YEAR)) and (ExpenseTable.spentOn lessEq asOf) and
                    ((ExpenseTable.ownerId eq ownerId) or handedIn)
            }.groupBy({ it[ExpenseTable.categoryId]!! }) { row ->
                Price(
                    expenseId = row[ExpenseTable.id],
                    perUnit = row[ExpenseTable.amountFils] / row[ExpenseTable.units],
                    mine = row[ExpenseTable.ownerId] == ownerId,
                    handedIn = row[handedIn],
                )
            }
    }

    private companion object {
        val withReceipts = ExpenseTable.join(ReceiptTable, JoinType.LEFT, ExpenseTable.id, ReceiptTable.expenseId)

        /** A number with one or two signs says nothing: every till begins at 1. */
        const val SHORTEST_NUMBER = 3

        /** One witness is enough for a finding; a sample receipt that hundreds have handed in must not be read hundreds of times. */
        const val MOST_WITNESSES = 50
    }
}

/** An invoice number as it is compared: letters and digits only, "cs-20 418" is "CS20418". */
private fun comparable(number: String): String = number.filter(Char::isLetterOrDigit).uppercase()

/** The same in SQL. */
private fun sameNumber(numbers: List<String>): Op<Boolean> =
    condition {
        append("(", ExpenseTable.invoiceNumber, " <> '' and upper(regexp_replace(", ExpenseTable.invoiceNumber)
        append(", '[^[:alnum:]]', '', 'g')) in (")
        numbers.forEachIndexed { index, number ->
            if (index > 0) append(", ")
            registerArgument(ExpenseTable.invoiceNumber.columnType, number)
        }
        append("))")
    }

/** At most four bits in a hundred differ. PostgreSQL refuses to compare rows of bits of different lengths, so that is asked first. */
internal fun samePicture(hash: PictureHash): Op<Boolean> =
    condition {
        val column: Column<PictureHash?> = ReceiptTable.pictureHash
        append("(case when length(", column, ") = ${hash.bits} then bit_count(", column, " # ")
        registerArgument(column.columnType, hash)
        append(") * 25 <= ${hash.bits} else false end)")
    }

private fun condition(sql: QueryBuilder.() -> Unit): Op<Boolean> =
    object : Op<Boolean>() {
        override fun toQueryBuilder(queryBuilder: QueryBuilder) = queryBuilder.sql()
    }
