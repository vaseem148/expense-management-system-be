package masroof.core.rule

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.MerchantName
import masroof.core.expense.PictureHash
import masroof.core.vat.Trn
import kotlin.math.abs

/**
 * The same receipt twice. Four kinds of evidence, the strongest first; the finding stands at the later one of the two and names the first.
 *
 * Evidence from the receipt itself (file, picture, invoice number) also counts between two people, as soon as the other one has handed it in. The
 * same shop, day and amount only counts for one person: two colleagues who eat the same lunch pay the same.
 */
internal fun duplicateReceipt(
    expense: ExpenseFacts,
    scene: Scene,
    rule: Rule,
): Finding? {
    val since = scene.asOf.minus(rule.settings.days!!, DateTimeUnit.DAY)
    val (basis, first) =
        scene.everything
            .filter { scene.cameFirst(it, expense) && (it.ownerId == expense.ownerId || it.claim?.submittedAt != null) }
            .mapNotNull { other -> sameReceipt(expense, other, since)?.let { it to other } }
            .minWithOrNull(compareBy<Pair<FindingBasis, ExpenseFacts>> { it.first }.thenBy { it.second.capturedAt })
            ?: return null
    // Two coffees on one day are no crime, and what was rejected may be handed in again with a good reason: one sentence is enough there.
    val certain = basis != FindingBasis.same_purchase && !first.wasRejected
    return Finding(
        code = FindingCode.duplicate_receipt,
        severity = if (certain) rule.severity else rule.severity.atMost(Severity.warn),
        details = FindingDetails(basis = basis, other = OtherExpense.of(first)),
    )
}

private fun sameReceipt(
    expense: ExpenseFacts,
    other: ExpenseFacts,
    since: LocalDate,
): FindingBasis? =
    when {
        // the same bytes are the same receipt, whatever day was typed and however long ago
        expense.receipt?.fileHash != null && expense.receipt.fileHash == other.receipt?.fileHash -> FindingBasis.same_file

        other.spentOn < since -> null

        samePicture(expense, other) -> FindingBasis.same_picture

        sameInvoice(expense, other) -> FindingBasis.same_invoice

        samePurchase(expense, other) -> FindingBasis.same_purchase

        else -> null
    }

/**
 * The same photo in another size or compression. Two receipts of one shop look alike, so the picture alone is not enough: neither the
 * number may differ, nor day and amount together.
 */
private fun samePicture(
    expense: ExpenseFacts,
    other: ExpenseFacts,
): Boolean {
    val one = expense.receipt?.pictureHash ?: return false
    val two = other.receipt?.pictureHash ?: return false
    if (!looksTheSame(one, two)) return false
    val number = number(expense)
    val otherNumber = number(other)
    if (number != null && otherNumber != null && number != otherNumber) return false
    return expense.spentOn == other.spentOn || expense.amount == other.amount
}

/** At most one bit in twenty-five differs. */
private fun looksTheSame(
    one: PictureHash,
    two: PictureHash,
): Boolean = one.distance(two)?.let { it * 25 <= one.bits } ?: false

/**
 * The same number from the same supplier. A small till begins at 1 every morning, so the number alone is not enough: the day has to be the
 * same, or the amount within one week.
 */
private fun sameInvoice(
    expense: ExpenseFacts,
    other: ExpenseFacts,
): Boolean {
    val number = number(expense) ?: return false
    if (number != number(other)) return false
    val trn = Trn.of(expense.invoice.trn)
    val otherTrn = Trn.of(other.invoice.trn)
    val sameSupplier = if (trn != null && otherTrn != null) trn == otherTrn else sameShop(expense, other)
    return sameSupplier &&
        (
            expense.spentOn == other.spentOn ||
                (expense.amount == other.amount && abs(expense.spentOn.daysUntil(other.spentOn)) <= 7)
        )
}

/** The same person, shop, day and amount, unless two different numbers show that there were two receipts. */
private fun samePurchase(
    expense: ExpenseFacts,
    other: ExpenseFacts,
): Boolean {
    if (expense.ownerId != other.ownerId || expense.spentOn != other.spentOn || expense.amount != other.amount) return false
    val number = number(expense)
    val otherNumber = number(other)
    return sameShop(expense, other) && (number == null || otherNumber == null || number == otherNumber)
}

private fun sameShop(
    expense: ExpenseFacts,
    other: ExpenseFacts,
): Boolean = MerchantName.key(expense.merchant).let { it.isNotEmpty() && it == MerchantName.key(other.merchant) }

/** The invoice number without punctuation; null when it is too short to say anything. */
private fun number(expense: ExpenseFacts): String? =
    expense.invoice.number
        .filter(Char::isLetterOrDigit)
        .uppercase()
        .takeIf { it.length >= 3 && it.any(Char::isDigit) }
