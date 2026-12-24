package masroof.service.vat

import masroof.core.money.Rate
import masroof.core.vat.Vat
import masroof.core.vat.VatDecision
import masroof.core.vat.VatJudgement
import masroof.service.db.ExpenseTable
import masroof.service.expense.ExpenseRows
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

/** What the law, our reading of it and the [decision] of finance make of the VAT of a stored expense. */
internal fun JdbcTransaction.judgeVat(
    expenseId: Uuid,
    decision: VatDecision?,
): VatJudgement {
    val row = ExpenseTable.select(ExpenseTable.rateMicro, ExpenseTable.rateDay).where { ExpenseTable.id eq expenseId }.single()
    val rate = Rate(row[ExpenseTable.rateMicro], row[ExpenseTable.rateDay])
    return Vat.judge(ExpenseRows.facts(this, listOf(expenseId)).single(), rate, decision)
}

/** Keeps it with the expense. Lists, sums and the report read only what is written here. */
internal fun VatJudgement.keep(expenseId: Uuid) {
    ExpenseTable.update({ ExpenseTable.id eq expenseId }) {
        it[vatStatus] = status
        it[vatFils] = onReceipt.amount
        it[reclaimedFils] = reclaimed.amount
        it[vatReasons] = reasons
    }
}
