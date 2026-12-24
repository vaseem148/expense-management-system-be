package masroof.service.reading

import masroof.core.expense.MerchantName
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.receipt.Found
import masroof.core.receipt.PaidHow
import masroof.core.receipt.Paper
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedReceipt
import masroof.core.receipt.ReaderHints
import masroof.core.receipt.ReceiptFields
import masroof.service.drawing.ReceiptArtist
import masroof.service.files.FileType
import masroof.service.files.Pictures

/** How often a field was right. [wrongButSure] is the number that matters most: nobody looks at such a field again. */
internal class FieldScore {
    var asked = 0
    var right = 0
    var missing = 0
    var wrong = 0
    var wrongButSure = 0
    var sure = 0

    val share: Double get() = if (asked == 0) 1.0 else right.toDouble() / asked
}

/** Lets the reader read receipts of which the truth is known, and counts. */
internal class ReaderMeasurement(
    private val reader: OwnReader,
    private val report: (String) -> Unit = {},
) {
    val fields = linkedMapOf<String, FieldScore>()
    var receipts = 0
    var complete = 0
    var milliseconds = 0L

    fun photo(
        seed: Int,
        level: Int,
        paper: Paper = Paper.strip,
    ) {
        val receipt = RandomReceipts.receipt(seed, paper)
        val picture = ReceiptArtist.picture(receipt, RandomReceipts.width(seed, level), RandomReceipts.shot(seed, level))
        read(seed, receipt, FileType.JPEG, Pictures.jpeg(picture, RandomReceipts.quality(level)))
    }

    fun pdf(seed: Int) {
        val receipt = RandomReceipts.receipt(seed, Paper.page)
        read(seed, receipt, FileType.PDF, ReceiptArtist.draw(receipt, FileType.PDF))
    }

    private fun read(
        seed: Int,
        receipt: PrintedReceipt,
        type: FileType,
        bytes: ByteArray,
    ) {
        val began = System.nanoTime()
        val result =
            reader.read(
                type,
                bytes,
                ReaderHints(RandomReceipts.today, listOf(RandomReceipts.OWN_NAME), RandomReceipts.OWN_TRN),
            )
        milliseconds += (System.nanoTime() - began) / 1_000_000
        receipts++
        compare(seed, receipt, result.fields)
    }

    private fun compare(
        seed: Int,
        receipt: PrintedReceipt,
        found: ReceiptFields,
    ) {
        val currency = Currency.of(receipt.currency) ?: Currency.AED
        val names =
            when (receipt.language) {
                PaperLanguage.english -> listOf(receipt.merchant.name)
                PaperLanguage.arabic -> listOfNotNull(receipt.merchant.nameAr)
                PaperLanguage.both -> listOfNotNull(receipt.merchant.name, receipt.merchant.nameAr)
            }.map(MerchantName::key)
        count(seed, "merchant", names.first(), found.merchant) { MerchantName.key(it) in names }
        count(seed, "day", receipt.day, found.spentOn) { it == receipt.day }
        count(seed, "total", Money(receipt.total, currency), found.total) { it == Money(receipt.total, currency) }
        count(seed, "VAT", receipt.vat?.let { Money(it, currency) }, found.vat) { it.amount == receipt.vat }
        count(seed, "TRN", receipt.merchant.trn, found.trn) { it == receipt.merchant.trn }
        count(seed, "number", receipt.number, found.invoiceNumber) { it.equals(receipt.number, ignoreCase = true) }
        count(seed, "kind", receipt.kind, Found(found.invoiceKind, 50)) { it == receipt.kind }
        val cash = receipt.payment?.let { it.how == PaidHow.cash }
        count(seed, "cash", cash, found.paidInCash?.let { Found(it, 50) }) { it == cash }
        val sums = found.lines.mapNotNull { it.total?.amount }.toMutableList()
        for (line in receipt.lines) {
            val at = sums.indexOf(line.total)
            count(seed, "lines", line.total, if (at < 0) null else Found(sums.removeAt(at), 50)) { true }
        }
        if (listOf(found.merchant, found.spentOn, found.total).all { it?.sure == true }) complete++
    }

    private fun <T> count(
        seed: Int,
        name: String,
        expected: Any?,
        found: Found<T>?,
        isRight: (T) -> Boolean,
    ) {
        val score = fields.getOrPut(name, ::FieldScore)
        score.asked++
        if (found?.sure == true) score.sure++
        if (found == null) {
            if (expected == null) score.right++ else score.missing++
        } else if (expected != null && isRight(found.value)) {
            score.right++
        } else {
            score.wrong++
            if (found.sure) score.wrongButSure++
        }
        val good = if (found == null) expected == null else expected != null && isRight(found.value)
        if (!good) report("$seed $name: $expected, read as ${found?.value} (${found?.confidence})")
    }

    fun table(): String =
        buildString {
            appendLine("$receipts receipts, $complete complete, ${milliseconds / maxOf(1, receipts)} ms each")
            appendLine("field      right  missing  wrong  wrong but sure   sure")
            for ((name, score) in fields) {
                appendLine(
                    "%-9s %5.1f%%  %5d    %4d   %6d          %4.0f%%".format(
                        java.util.Locale.ROOT,
                        name,
                        score.share * 100,
                        score.missing,
                        score.wrong,
                        score.wrongButSure,
                        score.sure * 100.0 / maxOf(1, score.asked),
                    ),
                )
            }
        }
}
