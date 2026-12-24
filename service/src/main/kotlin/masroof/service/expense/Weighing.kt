package masroof.service.expense

import kotlinx.datetime.LocalDate
import masroof.core.expense.Category
import masroof.core.expense.CategoryUnit
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.InClaim
import masroof.core.expense.Invoice
import masroof.core.expense.PaidWith
import masroof.core.expense.ReceiptFacts
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Rate
import masroof.core.money.Rates
import masroof.core.vat.Vat
import masroof.core.vat.VatDecision
import masroof.core.vat.VatJudgement
import masroof.service.api.ExpenseFields
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** One expense is worth at most a million dirhams: a finger that slips on a zero must not break the sums of the company. */
const val MOST_FILS = 100_000_000L

private val FIRST_DAY = LocalDate(2015, 1, 1)

/** What is known about an expense that was saved before; nothing for a new one. */
internal data class Before(
    val facts: ExpenseFacts?,
    val rate: Rate?,
    val decision: VatDecision?,
) {
    companion object {
        val nothing = Before(null, null, null)
    }
}

/** What was typed, turned into what is stored: trimmed, in dirhams, with a judgement about its VAT. */
internal class Weighed(
    val facts: ExpenseFacts,
    val rate: Rate,
    val vat: VatJudgement,
    /** What finance decided before, null when this is another receipt now. */
    val decision: VatDecision?,
)

/** Everything that is needed to weigh an expense, looked up before: this part knows neither the database nor the clock. */
internal class Scales(
    private val rates: Rates,
    private val categories: Map<Uuid, Category>,
    private val today: LocalDate,
) {
    /** What is wrong with it, all of it at once, so that a form can mark every field. What the contract checks is not checked again. */
    fun problems(
        fields: ExpenseFields,
        receiptIsMine: Boolean,
    ): List<FieldProblem> =
        buildList {
            fun wrong(
                field: String,
                code: FieldProblemCode,
                limit: Long? = null,
            ) = add(FieldProblem(field, code, limit))

            if (fields.spentOn > today) wrong("spentOn", FieldProblemCode.in_future)
            if (fields.spentOn < FIRST_DAY) wrong("spentOn", FieldProblemCode.too_small)
            if (fields.categoryId != null &&
                fields.categoryId !in categories
            ) {
                wrong("categoryId", FieldProblemCode.does_not_exist)
            }
            if (fields.paidInCash && fields.paidWith == PaidWith.company_card) wrong("paidInCash", FieldProblemCode.not_allowed)
            if (fields.receiptId != null && !receiptIsMine) wrong("receiptId", FieldProblemCode.does_not_exist)
            rates.on(fields.spentOn, fields.amount.currency)?.let { rate ->
                val fils = rate.toAed(fields.amount).amount
                if (fils > MOST_FILS) wrong("amount.amount", FieldProblemCode.too_large, most(rate, fields.amount.currency))
                if (fils < 1) wrong("amount.amount", FieldProblemCode.too_small)
            }
            fields.invoice.vat?.let { vat ->
                when {
                    vat.currency != fields.amount.currency -> {
                        wrong("invoice.vat.currency", FieldProblemCode.not_allowed)
                    }

                    vat.amount < 0 -> {
                        wrong("invoice.vat.amount", FieldProblemCode.too_small, 0)
                    }

                    vat.amount > fields.amount.amount -> {
                        wrong(
                            "invoice.vat.amount",
                            FieldProblemCode.too_large,
                            fields.amount.amount,
                        )
                    }
                }
            }
        }

    /** Only for fields without [problems]. */
    fun weigh(
        id: Uuid,
        ownerId: Uuid,
        fields: ExpenseFields,
        capturedAt: Instant,
        receipt: ReceiptFacts?,
        before: Before,
    ): Weighed {
        val old = before.facts
        // The rate was fixed when the expense was saved. It changes only with the day or the currency.
        val rate =
            before.rate?.takeIf { old != null && old.spentOn == fields.spentOn && old.amount.currency == fields.amount.currency }
                ?: rates.on(fields.spentOn, fields.amount.currency)!!
        val category = fields.categoryId?.let(categories::getValue)
        val facts =
            ExpenseFacts(
                id = id,
                ownerId = ownerId,
                merchant = fields.merchant.oneLine(),
                spentOn = fields.spentOn,
                amount = fields.amount,
                amountAed = rate.toAed(fields.amount),
                category = category,
                capturedAt = capturedAt,
                purpose = fields.purpose.oneLine(),
                paidWith = fields.paidWith,
                paidInCash = fields.paidInCash,
                // Three nights in a hotel that turned out to be a taxi: the taxi has no nights.
                units = if (category?.code?.unit == CategoryUnit.none) 1 else fields.units,
                attendees = fields.attendees.oneLine(),
                invoice = fields.invoice.let { it.copy(number = it.number.oneLine(), trn = it.trn.oneLine()) },
                justification = fields.justification.oneLine(),
                receipt = receipt,
                claim = old?.claim,
                transactionId = old?.transactionId,
            )
        val decision = before.decision?.takeIf { old != null && facts.sameForVat(old) }
        return Weighed(facts, rate, Vat.judge(facts, rate, decision), decision)
    }

    private fun most(
        rate: Rate,
        currency: Currency,
    ): Long =
        // A little less than the exact border in foreign money, where a unit is worth more than a fils: what the message says is accepted.
        generateSequence(
            MOST_FILS.toBigInteger() * MICRO * currency.perUnit.toBigInteger() / (rate.micro.toBigInteger() * FILS),
        ) {
            it -
                ONE
        }.map { it.toLong() }
            .first { rate.toAed(Money(it, currency)).amount <= MOST_FILS }

    private companion object {
        val MICRO: java.math.BigInteger = Rate.MICRO.toBigInteger()
        val FILS: java.math.BigInteger = Currency.AED.perUnit.toBigInteger()
        val ONE: java.math.BigInteger = java.math.BigInteger.ONE
    }
}

/** Whether finance would see the same receipt again, so that its decision still stands. */
private fun ExpenseFacts.sameForVat(old: ExpenseFacts): Boolean =
    amount == old.amount && spentOn == old.spentOn && category == old.category && invoice == old.invoice &&
        paidInCash == old.paidInCash && merchant == old.merchant && receipt?.id == old.receipt?.id

/**
 * Typed text as it is stored: no spaces around it, no line breaks and other signs that cannot be seen. A zero byte would not even fit into
 * PostgreSQL.
 */
internal fun String.oneLine(): String = map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
