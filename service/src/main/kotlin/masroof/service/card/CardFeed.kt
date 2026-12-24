package masroof.service.card

import kotlinx.datetime.LocalDate
import masroof.core.calendar.Dubai
import masroof.core.expense.MerchantName
import masroof.core.money.Money
import masroof.service.api.ActivityKind
import masroof.service.api.TransactionState
import masroof.service.db.CardTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.lockPeople
import masroof.service.expense.Findings
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** A line of the bank about a card. */
data class BankLine(
    val id: Uuid,
    val cardId: Uuid,
    /** The bank's own number of the payment. The same one again is the same payment. */
    val reference: String,
    /** As the bank writes it. */
    val merchant: String,
    val country: String?,
    val happenedOn: LocalDate,
    val postedOn: LocalDate?,
    /** In the currency of the merchant. */
    val amount: Money,
    /** What the bank takes, in dirhams, without the fee. */
    val billed: Money,
    val fee: Money,
)

/** Where card payments come in. In the demo a simulated bank writes them; a real one would be called here. */
class CardFeed(
    private val clock: Clock,
) {
    /** Takes a payment in, looks for its receipt and tells the holder. A line that is there already changes nothing. True when it was new. */
    fun record(
        tx: JdbcTransaction,
        line: BankLine,
    ): Boolean {
        val card = CardTable.selectAll().where { CardTable.id eq line.cardId }.single()
        val holder = card[CardTable.holderId]
        tx.lockPeople(listOf(holder))
        val now = clock.now()
        val inserted =
            CardTransactionTable.insertIgnore {
                it[id] = line.id
                it[worldId] = card[CardTable.worldId]
                it[cardId] = line.cardId
                it[holderId] = holder
                it[bankReference] = line.reference
                it[merchant] = line.merchant
                it[merchantKey] = MerchantName.key(line.merchant)
                it[country] = line.country
                it[happenedOn] = line.happenedOn
                it[postedOn] = line.postedOn
                it[currency] = line.amount.currency
                it[amountMinor] = line.amount.amount
                it[billedFils] = line.billed.amount
                it[feeFils] = line.fee.amount
                it[state] = TransactionState.open
                it[createdAt] = now
            }
        if (inserted.insertedCount == 0) return false
        CardTransactionTable
            .selectAll()
            .where { CardTransactionTable.id eq line.id }
            .single()
            .tell(tx, ActivityKind.card_paid, now, by = null)
        CardMatching.rematch(tx, holder, now)
        Findings(tx, holder).recheck(Dubai.today(clock))
        return true
    }
}
