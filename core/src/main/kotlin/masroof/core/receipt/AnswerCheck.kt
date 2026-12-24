package masroof.core.receipt

import kotlinx.datetime.LocalDate
import masroof.core.expense.MerchantName
import masroof.core.money.Currency
import masroof.core.money.Money

/** What somebody says that he saw on a receipt: a language model, for example. Nothing of it is believed yet. Amounts are in small units. */
data class ReceiptAnswer(
    val merchant: String? = null,
    val spentOn: LocalDate? = null,
    val trn: String? = null,
    val invoiceNumber: String? = null,
    /** The paper calls itself a tax invoice. */
    val saysTaxInvoice: Boolean = false,
    val customer: String? = null,
    /** Null when nothing on the paper says it. */
    val currency: Currency? = null,
    val net: Long? = null,
    val vat: Long? = null,
    /** Service, delivery, tips; what was taken off is negative. */
    val charges: List<Long> = emptyList(),
    val total: Long? = null,
    val cashGiven: Long? = null,
    val change: Long? = null,
    val paidInCash: Boolean? = null,
    val lines: List<AnswerLine> = emptyList(),
    /** What was hard to read, in the words of the one who read it. */
    val unclear: Set<AnswerField> = emptySet(),
)

data class AnswerLine(
    val text: String,
    val quantity: Int?,
    val total: Long?,
)

enum class AnswerField { merchant, day, trn, number, sums }

/**
 * Judges an answer with the rules that our own reader has to follow. An answer sounds sure even when it is wrong, so it is the arithmetic of
 * the receipt that decides whether a total is sure, and the calendar and the form of the number for the rest.
 */
class AnswerCheck(
    private val hints: ReaderHints,
) {
    fun check(answer: ReceiptAnswer): ReceiptFields {
        val trn = trn(answer)
        val (total, vat) = sums(answer)
        return ReceiptFields(
            merchant = merchant(answer, trn?.value),
            spentOn = answer.spentOn?.let { found(it, DAY + Plausible.day(it, hints.today), AnswerField.day in answer.unclear) },
            total = total,
            vat = vat,
            trn = trn,
            invoiceNumber = number(answer, trn?.value),
            invoiceKind = kind(answer, trn != null, vat != null),
            paidInCash = answer.paidInCash,
            lines = lines(answer),
        )
    }

    private fun merchant(
        answer: ReceiptAnswer,
        trn: String?,
    ): Found<String>? {
        val name = clean(answer.merchant) ?: return null
        if (name.count(Char::isLetter) < 2 || isUs(name)) return null
        hints.knownMerchants.firstOrNull { it.trn != null && it.trn == trn }?.let { return Found.of(it.name, 95) }
        val known = hints.knownMerchants.firstOrNull { MerchantName.key(it.name) == MerchantName.key(name) }
        return found(known?.name ?: name, MERCHANT, AnswerField.merchant in answer.unclear)
    }

    private fun trn(answer: ReceiptAnswer): Found<String>? {
        val digits = Letters.plain(answer.trn.orEmpty()).filter(Char::isDigit)
        if (digits.length !in Plausible.TRN_DIGITS - 2..Plausible.TRN_DIGITS + 2 || digits == hints.ownTrn) return null
        return found(digits, TRN + Plausible.trn(digits), AnswerField.trn in answer.unclear)
    }

    private fun number(
        answer: ReceiptAnswer,
        trn: String?,
    ): Found<String>? {
        val number = clean(answer.invoiceNumber)?.take(LONGEST_NUMBER) ?: return null
        if (number.none(Char::isDigit) || number.filter(Char::isDigit) == trn) return null
        return found(number, NUMBER, AnswerField.number in answer.unclear)
    }

    /**
     * Writes the sums down as they would stand on a receipt and lets our own rules find the total. When they find another one, or none, a
     * person has to look.
     */
    private fun sums(answer: ReceiptAnswer): Pair<Found<Money>?, Found<Money>?> {
        val currency = answer.currency ?: Currency.AED
        val rows = mutableListOf<Row>()

        fun write(
            label: String,
            amount: Long?,
        ) {
            if (amount == null) return
            val top = rows.size * 2 * HEIGHT
            val words = "$label ${Money(amount, currency)}".split(" ")
            rows +=
                Row(
                    words.mapIndexed { index, word ->
                        Word(word, index * 100, top, index * 100 + 90, top + HEIGHT, CLEAR_DIGITS)
                    },
                )
        }
        answer.lines.forEach { write("Goods", it.total) }
        write("Subtotal", answer.net)
        answer.charges.forEach { write(if (it < 0) "Discount" else "Service charge", it) }
        write("VAT", answer.vat)
        write("Total", answer.total)
        write("Cash", answer.cashGiven)
        write("Change", answer.change)

        val proven = SumReader(rows, ReceiptCurrency(currency, assumed = answer.currency == null)).read()

        fun judged(
            said: Long?,
            byRules: Found<Money>?,
        ): Found<Money>? {
            if (said == null || said < 0) return null
            val agreed = byRules?.takeIf { it.value.amount == said }
            // Who cannot read the sums may have made them fit.
            return found(Money(said, currency), agreed?.confidence ?: DISPUTED, AnswerField.sums in answer.unclear)
        }
        return judged(answer.total?.takeIf { it > 0 }, proven.total) to judged(answer.vat, proven.vat)
    }

    /** Only a paper that calls itself a tax invoice is one. A full one names the customer. */
    private fun kind(
        answer: ReceiptAnswer,
        hasTrn: Boolean,
        hasVat: Boolean,
    ): InvoiceKind =
        when {
            !answer.saysTaxInvoice -> InvoiceKind.none
            hasTrn && hasVat && isUs(answer.customer.orEmpty()) -> InvoiceKind.full
            else -> InvoiceKind.simplified
        }

    private fun lines(answer: ReceiptAnswer): List<FoundLine> =
        answer.lines.take(MOST_LINES).mapNotNull { line ->
            val text = clean(line.text) ?: return@mapNotNull null
            val total = line.total?.let { Money(it, answer.currency ?: Currency.AED) }
            FoundLine(text, line.quantity?.takeIf { it in 1..MOST_PIECES }, total)
        }

    private fun isUs(name: String): Boolean {
        val key = MerchantName.key(name)
        return key.isNotEmpty() && hints.ownNames.any { MerchantName.key(it) in key }
    }

    /** One line of plain text, or nothing. */
    private fun clean(text: String?): String? =
        text
            ?.map { if (it.isWhitespace() || it.isISOControl()) ' ' else it }
            ?.joinToString("")
            ?.split(" ")
            ?.filter(String::isNotEmpty)
            ?.joinToString(" ")
            ?.take(LONGEST_TEXT)
            ?.takeIf(String::isNotEmpty)

    private fun <T> found(
        value: T,
        confidence: Int,
        unclear: Boolean,
    ) = Found.of(value, if (unclear) minOf(confidence, UNCLEAR) else confidence)

    private companion object {
        const val MERCHANT = 92
        const val DAY = 82
        const val TRN = 82
        const val NUMBER = 90
        const val UNCLEAR = 55

        /** The sums do not add up to what was said. */
        const val DISPUTED = 45
        const val CLEAR_DIGITS = 97
        const val HEIGHT = 20
        const val LONGEST_TEXT = 120
        const val LONGEST_NUMBER = 40
        const val MOST_LINES = 40
        const val MOST_PIECES = 999
    }
}
