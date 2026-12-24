@file:OptIn(ExperimentalSerializationApi::class)

package masroof.core.vat

import kotlinx.datetime.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Invoice
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Rate
import masroof.core.money.mulDiv
import masroof.core.receipt.InvoiceKind
import masroof.core.vat.VatBasis.judgement
import masroof.core.vat.VatBasis.law

enum class VatStatus { recoverable, blocked, evidence_missing, no_vat, review }

/** `law`: it stands in the law. `judgement`: our own reading of it, which nobody has checked. */
enum class VatBasis { law, judgement }

enum class VatReasonCode {
    evidence_ok,
    not_a_tax_invoice,
    trn_missing,
    trn_wrong,
    vat_not_shown,
    vat_sum_wrong,
    full_invoice_needed,
    cash_above_limit,
    entertainment,
    staff_benefit,
    exempt_transport,
    zero_rated,
    outside_scope,
    foreign_supplier,
    travel_need,
    mixed_use,
    recipient_unchecked,
    decided,
}

/**
 * One reason for a status, with the article it stands on: "Law" is the Federal Decree-Law 8 of 2017 on Value Added Tax, "Reg." its Executive
 * Regulation (Cabinet Decision 52 of 2017), both as they read since 1 October 2026.
 */
@Serializable
data class VatReason(
    val code: VatReasonCode,
    val basis: VatBasis,
    val article: String?,
    @EncodeDefault(NEVER) val expected: Money? = null,
    @EncodeDefault(NEVER) val found: Money? = null,
    @EncodeDefault(NEVER) val limit: Money? = null,
)

/** What a person in finance has decided about the VAT of an expense. */
enum class VatDecision { reclaim, refuse }

/** What follows from a receipt for the VAT, in dirhams. */
@Serializable
data class VatJudgement(
    val status: VatStatus,
    /** The VAT that the receipt shows. */
    val onReceipt: Money,
    /** What goes into the VAT return. */
    val reclaimed: Money,
    /** The strongest one first. */
    val reasons: List<VatReason>,
) {
    /** Whether finance may decide otherwise: only where our own judgement stands, never against the law or against missing evidence. */
    val mayBeDecided: Boolean
        get() =
            status != VatStatus.evidence_missing && status != VatStatus.no_vat &&
                reasons.none { it.basis == law && it.code.forbids }
}

/** Reasons that take the VAT away. A decision of a person cannot change them when they come from the law. */
internal val VatReasonCode.forbids: Boolean
    get() = this != VatReasonCode.evidence_ok && this != VatReasonCode.travel_need && this != VatReasonCode.decided

/**
 * What a company that is registered for VAT in the UAE may reclaim of the VAT on its expenses.
 *
 * The questions stand in the order in which an accountant asks them. Is there VAT of the UAE on it at all? Does the law keep it, whatever the
 * receipt says? Is the receipt good enough as evidence? And at the end: was it for the business? The last one is where a program can only
 * suppose, so there the basis is `judgement` and a person may decide otherwise.
 *
 * What it does not do: the reverse charge on services from abroad (Article 48 of the Decree-Law), the yearly limit of cash payments of the whole
 * company (a million dirhams in twelve months), and invoices in the electronic format that becomes compulsory step by step.
 */
object Vat {
    /** The standard rate, Article 3 of the Decree-Law. */
    const val PERCENT = 5L

    /** Up to this sum a simplified tax invoice is enough for a company that is registered itself: Article 59(5)(b) of the Executive Regulation. */
    val SIMPLIFIED_UP_TO = Money.aed(1_000_000)

    /** Above this value of a supply nothing is given back when it was paid in cash: Ministerial Decision 256 of 2026. */
    val CASH_UP_TO = Money.aed(10_000_000)
    val CASH_COUNTS_FROM = LocalDate(2027, 1, 1)

    /** Every line of a receipt may be rounded on its own: ten lines, each half a fils off, make five. */
    private const val ROUNDING = 5L

    /** The VAT inside of a total, to the nearest fils (Article 61 of the Executive Regulation). */
    fun included(total: Money): Money = Money(mulDiv(total.amount, PERCENT, 100 + PERCENT), total.currency)

    /** The VAT that comes on top of a sum, to the nearest fils. It is the same as [included] of the two together. */
    fun onTop(net: Money): Money = Money(mulDiv(net.amount, PERCENT, 100), net.currency)

    /**
     * Whether this can be the 5 % of that total. More it can never be. A little less is usual, because a tip or the tourism fee of a hotel carry
     * no VAT; when more than a quarter of the total is without, something was read or written wrong.
     */
    fun fits(
        vat: Money,
        total: Money,
    ): Boolean {
        val most = included(total).amount
        return vat.amount > 0 && vat.amount in (most * 3 / 4 - ROUNDING)..(most + ROUNDING)
    }

    /** `rate`: the rate with which the expense was turned into dirhams. `decision`: what finance has decided, if anybody has. */
    fun judge(
        expense: ExpenseFacts,
        rate: Rate,
        decision: VatDecision? = null,
    ): VatJudgement {
        val shown = expense.invoice.vat?.let(rate::toAed) ?: Money.zero()
        val (status, reasons) = read(expense, shown)
        val ours = VatJudgement(status, shown, if (status == VatStatus.recoverable) shown else Money.zero(), reasons)
        if (decision == null || !ours.mayBeDecided) return ours
        val byPerson = listOf(VatReason(VatReasonCode.decided, judgement, null)) + reasons
        return when (decision) {
            VatDecision.reclaim -> VatJudgement(VatStatus.recoverable, shown, shown, byPerson)
            VatDecision.refuse -> VatJudgement(VatStatus.blocked, shown, Money.zero(), byPerson)
        }
    }

    private fun read(
        expense: ExpenseFacts,
        shown: Money,
    ): Pair<VatStatus, List<VatReason>> {
        withoutVat(expense)?.let { reason ->
            // A registered shop prints VAT although there should be none, such as the fee of the app that sent the taxi: a person has to look.
            val contradicts = shown.amount > 0 && Trn.of(expense.invoice.trn) != null
            return if (contradicts) {
                VatStatus.review to listOf(reason.copy(basis = judgement))
            } else {
                VatStatus.no_vat to listOf(reason)
            }
        }
        val kept = kept(expense, shown)
        if (kept.isNotEmpty()) return VatStatus.blocked to kept
        val missing = missing(expense)
        if (missing.isNotEmpty()) return VatStatus.evidence_missing to missing

        val evidence =
            VatReason(
                VatReasonCode.evidence_ok,
                law,
                "Law 55(1)(a), ${if (expense.invoice.isFull) "Reg. 59(1)" else "Reg. 59(2)"}",
            )
        val doubts = doubts(expense)
        if (doubts.isNotEmpty()) return VatStatus.review to doubts + evidence
        return VatStatus.recoverable to
            when (expense.category?.code) {
                CategoryCode.hotel, CategoryCode.travel_meal -> {
                    listOf(evidence, VatReason(VatReasonCode.travel_need, judgement, "Reg. 53(1)(c), 53(2)(a)"))
                }

                else -> {
                    listOf(evidence)
                }
            }
    }

    /** Why there should be no VAT of the UAE on it. */
    private fun withoutVat(expense: ExpenseFacts): VatReason? {
        val code = expense.category?.code
        // Who charges in foreign money and names no TRN of the UAE is a supplier from abroad: a hotel in London, software from America.
        if (expense.amount.currency != Currency.AED && Trn.of(expense.invoice.trn) == null) {
            return VatReason(VatReasonCode.foreign_supplier, judgement, if (code == CategoryCode.software) "Law 48(1)" else null)
        }
        return when (code) {
            CategoryCode.taxi -> VatReason(VatReasonCode.exempt_transport, law, "Law 46(4), Reg. 45")

            CategoryCode.flight -> VatReason(VatReasonCode.zero_rated, law, "Law 45(2)")

            CategoryCode.government_fee -> VatReason(VatReasonCode.outside_scope, law, "Law 10(1)")

            // Nobody supplies anything for a fine. That is how everybody reads the law; no article says it in words.
            CategoryCode.fine -> VatReason(VatReasonCode.outside_scope, judgement, null)

            else -> null
        }
    }

    /** What the law does not give back, however good the receipt is. */
    private fun kept(
        expense: ExpenseFacts,
        shown: Money,
    ): List<VatReason> =
        buildList {
            when (expense.category?.code) {
                CategoryCode.client_meal -> {
                    add(VatReason(VatReasonCode.entertainment, law, "Reg. 53(1)(a)"))
                }

                CategoryCode.team_event -> {
                    add(VatReason(VatReasonCode.staff_benefit, law, "Reg. 53(1)(c)"))
                }

                else -> {}
            }
            // The value of a supply is what was paid less the VAT: Article 34 of the Decree-Law.
            if (expense.paidInCash && expense.spentOn >= CASH_COUNTS_FROM && expense.amountAed - shown > CASH_UP_TO) {
                add(VatReason(VatReasonCode.cash_above_limit, law, "Reg. 54(3), Min. Dec. 256/2026", limit = CASH_UP_TO))
            }
        }

    /** What is missing before the receipt is a tax invoice with which VAT can be reclaimed. */
    private fun missing(expense: ExpenseFacts): List<VatReason> =
        buildList {
            val invoice = expense.invoice
            val clause = if (invoice.isFull) "Reg. 59(1)" else "Reg. 59(2)"
            if (expense.receipt == null || invoice.kind == InvoiceKind.none) {
                add(VatReason(VatReasonCode.not_a_tax_invoice, law, "Law 55(1)(a)"))
            }
            if (expense.receipt == null) return@buildList
            when {
                invoice.trn.isBlank() -> add(VatReason(VatReasonCode.trn_missing, law, "$clause(b)"))
                Trn.of(invoice.trn) == null -> add(VatReason(VatReasonCode.trn_wrong, law, "$clause(b)"))
            }
            val vat = invoice.vat
            when {
                vat == null -> {
                    add(VatReason(VatReasonCode.vat_not_shown, law, if (invoice.isFull) "$clause(k)" else "$clause(e)"))
                }

                !fits(vat, expense.amount) -> {
                    add(
                        VatReason(
                            VatReasonCode.vat_sum_wrong,
                            law,
                            "Law 3, Reg. 61",
                            expected = included(expense.amount),
                            found = vat,
                        ),
                    )
                }
            }
            if (invoice.kind == InvoiceKind.simplified && expense.amountAed > SIMPLIFIED_UP_TO) {
                add(VatReason(VatReasonCode.full_invoice_needed, law, "Reg. 59(5)(b)", limit = SIMPLIFIED_UP_TO))
            }
        }

    /** What only a person can answer. */
    private fun doubts(expense: ExpenseFacts): List<VatReason> =
        buildList {
            when (expense.category?.code) {
                CategoryCode.fuel_parking, CategoryCode.phone, CategoryCode.other, null -> {
                    add(VatReason(VatReasonCode.mixed_use, judgement, "Reg. 53(1)(c)"))
                }

                else -> {}
            }
            // Up to the limit a simplified invoice would do, which names nobody.
            if (expense.invoice.isFull && expense.amountAed > SIMPLIFIED_UP_TO) {
                add(VatReason(VatReasonCode.recipient_unchecked, judgement, "Reg. 59(1)(c)"))
            }
            // A supplier of the UAE that charges in dollars has to show the VAT in dirhams too.
            if (expense.amount.currency != Currency.AED) {
                add(
                    VatReason(
                        VatReasonCode.vat_not_shown,
                        judgement,
                        if (expense.invoice.isFull) "Reg. 59(1)(k)" else "Reg. 59(2)(e)",
                    ),
                )
            }
        }

    private val Invoice.isFull get() = kind == InvoiceKind.full
}
