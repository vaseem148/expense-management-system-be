package masroof.core.receipt

import kotlinx.datetime.LocalDate
import masroof.core.expense.MerchantName
import masroof.core.money.Money
import kotlin.math.abs

/**
 * Text in, fields out: finds merchant, day, sums, TRN and the rest in the words of a receipt. It knows no picture and no file, so the text of
 * a PDF goes the same way as what a recogniser saw in a photo.
 */
class ReceiptReader(
    private val hints: ReaderHints,
) {
    fun read(pages: List<PageText>): ReceiptFields {
        val rows = pages.flatMap(PageText::rows)
        if (rows.isEmpty()) return ReceiptFields()
        val currency = ReceiptCurrency.of(rows)
        val sums = SumReader(rows, currency).read()
        val trn = trn(rows)
        return ReceiptFields(
            merchant = merchant(rows, trn?.value),
            spentOn = day(rows),
            total = sums.total,
            vat = sums.vat,
            trn = trn,
            invoiceNumber = number(rows, trn?.value),
            invoiceKind = kind(rows, trn != null, sums.vat != null),
            paidInCash = sums.paidInCash,
            lines = LineReader(rows, currency.value).read(),
        )
    }

    // ------------------------------------------------------------------------------------------------ the day

    private fun day(rows: List<Row>): Found<LocalDate>? {
        class Candidate(
            val day: LocalDate,
            val score: Int,
        )
        val found =
            rows.flatMapIndexed { index, row ->
                val labelled =
                    Labels.saysDate(row) || (index > 0 && Labels.saysDate(rows[index - 1]) && rows[index - 1].isOnlyLabel())
                val other = Labels.saysOtherDate(row) && !labelled
                PrintedDays.of(row, hints.today).map { printed ->
                    var score = 58 + Plausible.day(printed.day, hints.today)
                    if (labelled) score += 14
                    if (other) score -= 30
                    if (time.containsMatchIn(row.text)) score += 8
                    if (printed.spelled) score += 8
                    if (printed.ambiguous) score -= 4
                    score -= (GOOD - printed.confidence).coerceAtLeast(0) / 2
                    Candidate(printed.day, score)
                }
            }
        val best = found.maxByOrNull(Candidate::score) ?: return null
        val rival = found.filter { it.day != best.day }.maxOfOrNull(Candidate::score) ?: 0
        val agreed = found.count { it.day == best.day } > 1
        val score = best.score + (if (agreed) 8 else 0) - (if (best.score - rival < 10) 16 else 0)
        return if (score < LEAST) null else Found.of(best.day, score)
    }

    private fun Row.isOnlyLabel() = words.none { word -> word.text.any(Char::isDigit) }

    // ------------------------------------------------------------------------------------------------ the TRN

    /** Fifteen digits, sometimes in groups. The one of the customer (us) is on a full invoice too, further down. */
    private fun trn(rows: List<Row>): Found<String>? {
        class Candidate(
            val digits: String,
            val score: Int,
        )
        var customer = false
        val found =
            rows.flatMapIndexed { index, row ->
                if (Labels.saysCustomer(row)) customer = true
                val labelled =
                    Labels.saysTrn(row) || (index > 0 && Labels.saysTrn(rows[index - 1]) && rows[index - 1].isOnlyLabel())
                numbers(row, labelled).map { (digits, confidence) ->
                    var score = (if (labelled) 78 else 40) + Plausible.trn(digits)
                    if (customer || digits == hints.ownTrn) score -= 40
                    score -= (GOOD - confidence).coerceAtLeast(0) / 2
                    Candidate(digits, score)
                }
            }
        val best = found.maxByOrNull(Candidate::score) ?: return null
        if (best.digits == hints.ownTrn || best.score < LEAST) return null
        return Found.of(best.digits, best.score)
    }

    private fun numbers(
        row: Row,
        labelled: Boolean,
    ): List<Pair<String, Int>> {
        val runs = mutableListOf<MutableList<Word>>()
        for (word in row.words) {
            val text = Letters.plain(word.text).trim('.', ',', ':', '#', '(', ')')
            val isNumber = text.isNotEmpty() && text.all { it.isDigit() || it == '-' }
            val piece = word.copy(text = if (isNumber) text else text.takeLastWhile(Char::isDigit))
            val last = runs.lastOrNull()?.lastOrNull()
            if (piece.text.isEmpty()) {
                runs += mutableListOf<Word>()
            } else if (isNumber && last != null && word.left - last.right < row.height) {
                runs.last() += piece
            } else {
                runs += mutableListOf(piece)
            }
        }
        val lengths =
            if (labelled) {
                Plausible.TRN_DIGITS - 2..Plausible.TRN_DIGITS + 2
            } else {
                Plausible.TRN_DIGITS..Plausible.TRN_DIGITS
            }
        return runs.filter { it.isNotEmpty() }.mapNotNull { run ->
            val digits = run.joinToString("") { it.text }.filter(Char::isDigit)
            if (digits.length in lengths) digits to run.minOf(Word::confidence) else null
        }
    }

    // ------------------------------------------------------------------------------------------------ the number of the invoice

    private fun number(
        rows: List<Row>,
        trn: String?,
    ): Found<String>? {
        class Candidate(
            val text: String,
            val score: Int,
        )
        val found = mutableListOf<Candidate>()
        rows.forEachIndexed { index, row ->
            for ((order, words) in listOf(row.words, row.words.reversed()).withIndex()) {
                if (order == 1 && !row.hasArabic) continue
                val behind = behindNumberLabel(words) ?: continue
                val (rest, strength) = behind
                val here = rest.firstNotNullOfOrNull { word -> numberOf(word, trn)?.let { it to word.confidence } }
                val below =
                    if (rest.isEmpty()) {
                        rows.getOrNull(index + 1)?.words?.firstNotNullOfOrNull { word ->
                            numberOf(word, trn)?.let {
                                it to
                                    word.confidence
                            }
                        }
                    } else {
                        null
                    }
                val (text, confidence) = here ?: below ?: continue
                var score = strength - (if (here == null) 15 else 0) - (GOOD - confidence).coerceAtLeast(0) / 2
                // O and 0, l and 1 look the same, and here no word and no sum tells which one it is.
                if (text.any { it in "OoIl" } && text.any(Char::isDigit)) score -= 8
                found += Candidate(text, score - index / 12)
            }
        }
        val best = found.maxByOrNull(Candidate::score) ?: return null
        return if (best.score < LEAST) null else Found.of(best.text, best.score)
    }

    /** The words behind the label of a number ("Invoice No"), and how clear that label is. */
    private fun behindNumberLabel(words: List<Word>): Pair<List<Word>, Int>? {
        val plain = words.map { Letters.words(it.text) }
        val flat = plain.flatMapIndexed { index, parts -> parts.map { it to index } }
        for (phrase in Labels.numberPhrases) {
            val at = Labels.position(flat.map { it.first }, phrase)
            if (at < 0) continue
            val last = flat[at + phrase.size - 1].second
            // "Invoice No:CS-20418" is one word for the recogniser.
            val own = Letters.plain(words[last].text)
            val attached = own.substringAfterLast(':', "").ifEmpty { own.substringAfterLast('#', "") }
            val rest = words.drop(last + 1).dropWhile { Letters.words(it.text).firstOrNull() in fillers }
            val behind = if (attached.any(Char::isDigit)) listOf(words[last].copy(text = attached)) + rest else rest
            return behind to if (phrase.size > 1 || own.endsWith("#") || behind !== rest) 86 else 70
        }
        return null
    }

    private fun numberOf(
        word: Word,
        trn: String?,
    ): String? {
        val text = Letters.plain(word.text).trim('.', ',', ':', ';', '#', '|', '*', '(', ')')
        if (text.length !in 2..30 || text.none(Char::isDigit) || !text.matches(numberShape)) return null
        if (text == trn || text.matches(dayShape) || text.contains(':') || text.matches(moneyShape)) return null
        return text
    }

    // ------------------------------------------------------------------------------------------------ who sold it

    /** A piece of a row: on an invoice the supplier stands on the left and "Tax Invoice" on the right. */
    private class Piece(
        val words: List<Word>,
        val row: Int,
    ) {
        /** Of a word with a tall letter: "sauce" is not as high as "Sauce", in the same size of print. */
        val height = words.maxOf(Word::height)
        val center = (words.minOf(Word::left) + words.maxOf(Word::right)) / 2
        val asRow = Row(words)
        val text: String =
            (if (asRow.hasArabic) words.reversed() else words)
                .joinToString(" ") { Letters.plain(it.text) }
                .trim { !it.isLetterOrDigit() && it != ')' }
        val letters = text.count(Char::isLetter)
        val confidence = words.sumOf { it.confidence * it.text.length } / words.sumOf { it.text.length }.coerceAtLeast(1)
        val weakest = words.filter { it.text.length > 1 }.minOfOrNull(Word::confidence) ?: 0
    }

    private fun merchant(
        rows: List<Row>,
        trn: String?,
    ): Found<String>? {
        hints.knownMerchants.firstOrNull { it.trn != null && it.trn == trn }?.let { return Found.of(it.name, 95) }
        val usual = rows.map(Row::height).sorted()[rows.size / 2].coerceAtLeast(1)
        val end =
            rows.indexOfFirst { Labels.saysCustomer(it) || Labels.kindOf(it) != RowKind.NONE }.let {
                if (it <
                    0
                ) {
                    rows.size
                } else {
                    it
                }
            }
        val pieces =
            rows
                .take(minOf(end, HEAD))
                .flatMapIndexed { index, row -> pieces(row, index) }
                .filter(::canBeName)
        val known = pieces.firstNotNullOfOrNull { piece -> knownAs(piece.text)?.let { it to piece } }
        if (known != null) return Found.of(known.first.name, 93)
        val (best, ownScore) = pieces.map { it to nameScore(it, usual) }.maxByOrNull { it.second } ?: return null
        // The head of a receipt: the name, and below it where the shop is, its telephone or its TRN.
        val below = rows.drop(best.row + 1).take(3)
        val isHead = below.any { Labels.isContact(it) || Labels.saysTrn(it) || ',' in it.text }
        val isLargest = pieces.none { it !== best && it.height > best.height * 1.1 }
        val score = ownScore + (if (isHead) 10 else 0) + (if (isLargest) 6 else 0)
        // A long name takes two lines of the same size in the middle of the paper.
        val second =
            pieces.firstOrNull {
                it.row == best.row + 1 &&
                    abs(it.height - best.height) <= best.height * 0.2 &&
                    it.height > usual * 1.2 &&
                    abs(it.center - best.center) < best.height * 2 &&
                    it.asRow.hasArabic == best.asRow.hasArabic &&
                    it.text.none { letter -> letter == ',' || letter.isDigit() }
            }
        val name = if (second == null) best.text else "${best.text} ${second.text}"
        return Found.of(name.take(LONGEST_NAME), score - if (second == null) 0 else 6)
    }

    private fun pieces(
        row: Row,
        index: Int,
    ): List<Piece> {
        val pieces = mutableListOf(mutableListOf<Word>())
        for (word in row.words) {
            val last = pieces.last().lastOrNull()
            if (last != null && word.left - last.right > row.height * 2.2) pieces += mutableListOf<Word>()
            pieces.last() += word
        }
        return pieces.map { Piece(inOneLanguage(it), index) }
    }

    /** A name is English or Arabic. A single word of the other language in it is a shadow or a fold that looked like letters. */
    private fun inOneLanguage(words: List<Word>): List<Word> {
        val arabic = words.filter { word -> word.text.any { it in 'ء'..'ي' } }
        val latin = words.filter { word -> word.text.any { it in 'a'..'z' || it in 'A'..'Z' } }
        if (arabic.isEmpty() || latin.isEmpty()) return words
        val more = if (arabic.sumOf { it.text.length } > latin.sumOf { it.text.length }) latin else arabic
        return words - more.toSet()
    }

    private fun canBeName(piece: Piece): Boolean {
        val row = piece.asRow
        if (piece.letters < 3 || piece.letters * 2 < piece.text.length) return false
        if (Labels.isTitle(row) || Labels.saysTrn(row) || Labels.saysDate(row) || Labels.isContact(row)) return false
        if (hints.ownNames.any { MerchantName.key(it) == MerchantName.key(piece.text) }) return false
        return PrintedDays.of(row, hints.today).isEmpty()
    }

    private fun nameScore(
        piece: Piece,
        usual: Int,
    ): Int {
        val larger = piece.height.toDouble() / usual
        var score = 56
        score += ((larger - 1) * 45).toInt().coerceIn(-15, 22)
        if (piece.asRow.english.any { it in legalForms }) score += 14
        if (piece.row == 0) score += 8
        score -= piece.row * 5
        // An address has commas and house numbers; the name of a shop seldom does.
        if (',' in piece.text) score -= 12
        if (piece.text.any(Char::isDigit)) score -= 6
        // Where both are printed, the English name is the one that the bank writes too.
        if (piece.asRow.hasArabic) score -= 7
        score -= (GOOD - piece.confidence).coerceAtLeast(0)
        score -= (DOUBTFUL - piece.weakest).coerceAtLeast(0) / 2
        return score
    }

    private fun knownAs(text: String): KnownMerchant? {
        val key = MerchantName.key(text)
        if (key.length < 4) return null
        return hints.knownMerchants
            .map { it to Letters.likeness(MerchantName.key(it.name), key) }
            .filter { it.second >= SAME_NAME }
            .maxByOrNull { it.second }
            ?.first
    }

    // ------------------------------------------------------------------------------------------------ what kind of paper it is

    /** Only a paper that calls itself a tax invoice is one. A full one names the customer. */
    private fun kind(
        rows: List<Row>,
        hasTrn: Boolean,
        hasVat: Boolean,
    ): InvoiceKind {
        if (rows.none(Labels::isTaxInvoice)) return InvoiceKind.none
        val own = hints.ownNames.map(MerchantName::key)
        val named =
            rows.any { row ->
                val text = MerchantName.key(row.text)
                own.any { it in text } || (hints.ownTrn != null && hints.ownTrn in row.text.filter(Char::isDigit))
            }
        return if (named && hasTrn && hasVat) InvoiceKind.full else InvoiceKind.simplified
    }

    private companion object {
        const val GOOD = 88
        const val DOUBTFUL = 75
        const val LEAST = 30
        const val HEAD = 10
        const val LONGEST_NAME = 120
        const val SAME_NAME = 0.86
        val time = Regex("(?<![0-9])[0-2]?[0-9]:[0-5][0-9]")
        val numberShape = Regex("[\\p{L}0-9][\\p{L}0-9/_.-]*")
        val dayShape = Regex("[0-9]{1,4}[-/.][0-9]{1,2}[-/.][0-9]{1,4}")
        val moneyShape = Regex("[0-9]{1,3}(,[0-9]{3})*\\.[0-9]{2}")
        val fillers = setOf("no", "number", "id", "رقم")
        val legalForms =
            setOf(
                "llc",
                "ltd",
                "fze",
                "fzco",
                "dmcc",
                "est",
                "trading",
                "restaurant",
                "cafe",
                "hotel",
                "ذ",
                "للتجاره",
                "مطعم",
                "شركه",
            )
    }
}
