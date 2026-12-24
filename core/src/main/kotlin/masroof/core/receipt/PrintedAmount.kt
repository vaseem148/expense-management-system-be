package masroof.core.receipt

import masroof.core.money.Currency

/** A number on a receipt that can be a sum of money. */
internal data class PrintedAmount(
    /** In the smallest unit of the currency of the receipt. */
    val value: Long,
    val left: Int,
    val right: Int,
    val height: Int,
    /** How sure the recogniser is of the digits. */
    val confidence: Int,
    /** "45" without decimals: it can just as well be a table, a day or a number of things. */
    val whole: Boolean,
    val currency: Currency?,
)

/** Finds sums of money in the rows of a receipt, however they are written: 1,890.00 · 1890.00 · AED18.50 · 18,50 € · -5.00 · ١٨٫٥٠ */
internal object PrintedAmounts {
    /** How the currencies are written on receipts. What can mean several (a rial, a dollar) counts for the first one. */
    private val names: Map<String, Currency> =
        buildMap {
            Currency.entries.forEach { put(it.name.lowercase(), it) }
            for (name in listOf(
                "dhs",
                "dhs.",
                "dh",
                "dh.",
                "dirham",
                "dirhams",
                "د.إ",
                "د.ا",
                "درهم",
                "دراهم",
                "\u20C3",
                "ae0",
                "aeo",
            )) {
                put(name, Currency.AED)
            }
            for (name in listOf("$", "us$", "usd$")) put(name, Currency.USD)
            for (name in listOf("€", "euro")) put(name, Currency.EUR)
            for (name in listOf("£", "gbp£")) put(name, Currency.GBP)
            for (name in listOf("sr", "ر.س", "ريال", "\u20C1")) put(name, Currency.SAR)
            for (name in listOf("qr", "ر.ق")) put(name, Currency.QAR)
            for (name in listOf("kd", "د.ك")) put(name, Currency.KWD)
            for (name in listOf("bd", "د.ب")) put(name, Currency.BHD)
            for (name in listOf("ro", "r.o", "ر.ع")) put(name, Currency.OMR)
            for (name in listOf("₹", "rs", "rs.")) put(name, Currency.INR)
            for (name in listOf("¥")) put(name, Currency.JPY)
            for (name in listOf("s$")) put(name, Currency.SGD)
        }

    private val units =
        setOf("%", "km", "كم", "kg", "كجم", "g", "gm", "l", "ltr", "litre", "litres", "لتر", "ml", "gb", "mb", "cm", "mm", "min")

    private val withCurrency = Regex("^([^0-9.,+-]{0,8}?)([-+(]?)([0-9][0-9.,' ]*|[.,][0-9]{2})\\)?(-?)([^0-9.,]{0,8})$")
    private val inWords = Regex("[.:;*)]+$|^[*:;(]+")

    fun currencyOf(text: String): Currency? {
        val word = Letters.plain(text).lowercase().replace(inWords, "")
        return names[word] ?: names[word.trimEnd('.')]
    }

    /** All amounts of a row, from left to right. */
    fun of(
        row: Row,
        decimals: Int,
    ): List<PrintedAmount> {
        val pieces = joined(row)
        return pieces.mapIndexedNotNull { index, piece ->
            val before = pieces.getOrNull(index - 1)
            val after = pieces.getOrNull(index + 1)
            // 5 % is no money, and neither is the 14.2 of "14.2 km".
            val isMeasured = after != null && after.text.lowercase().trimEnd('.', ')', ',') in units
            if (isMeasured || piece.text.endsWith("%") || piece.text.startsWith("*") || piece.text.startsWith("#")) {
                return@mapIndexedNotNull null
            }
            amount(piece, decimals, before?.let { currencyOf(it.text) } ?: after?.let { currencyOf(it.text) })
        }
    }

    /** The recogniser sees a gap in "1,890 .00". What stands close together and only makes sense together is one number. */
    private fun joined(row: Row): List<Word> {
        val pieces = mutableListOf<Word>()
        for (word in row.words) {
            val text = Letters.plain(word.text)
            val last = pieces.lastOrNull()
            val close = last != null && word.left - last.right < row.height * 0.6
            val belongs =
                last != null &&
                    (
                        (last.text.last().isDigit() && text.matches(decimalsOnly)) ||
                            (last.text.matches(endsWithPoint) && text.matches(twoDigits)) ||
                            (last.text in listOf("-", "(") && text.first().isDigit())
                    )
            if (close && belongs) {
                pieces[pieces.lastIndex] =
                    last.copy(
                        text = last.text + text,
                        right = word.right,
                        confidence = minOf(last.confidence, word.confidence) - JOINED,
                    )
            } else {
                pieces += word.copy(text = text)
            }
        }
        return pieces
    }

    private val decimalsOnly = Regex("[.,][0-9]{2,3}")
    private val endsWithPoint = Regex(".*[0-9][.,]")
    private val twoDigits = Regex("[0-9]{2}")

    private fun amount(
        word: Word,
        decimals: Int,
        neighbour: Currency?,
    ): PrintedAmount? {
        val text = word.text.trim(':', ';', '*', '=', '|')
        val match = withCurrency.matchEntire(text) ?: withCurrency.matchEntire(withDigits(text)) ?: return null
        val (front, sign, number, minusBehind, back) = match.destructured
        val own = currencyOf(front) ?: currencyOf(back)
        // Letters around a number make it a name: A4, CS-20418, 14inch.
        if (own == null && (front.any(Char::isLetterOrDigit) || back.any(Char::isLetterOrDigit))) return null
        val (value, whole) = value(number, decimals) ?: return null
        val repaired = text != word.text.trim(':', ';', '*', '=', '|') || withCurrency.matchEntire(text) == null
        return PrintedAmount(
            value = if (sign == "-" || sign == "(" || minusBehind == "-") -value else value,
            left = word.left,
            right = word.right,
            height = word.height,
            confidence = (word.confidence - if (repaired) REPAIRED else 0).coerceIn(0, 100),
            whole = whole,
            currency = own ?: neighbour,
        )
    }

    /** "l8.O0" is 18.00, but only where the rest is digits already. */
    private fun withDigits(text: String): String {
        val digits = text.count(Char::isDigit)
        if (digits == 0 || digits * 2 < text.count(Char::isLetterOrDigit)) return text
        return text
            .map {
                when (it) {
                    'O', 'o', 'D', 'Q' -> '0'
                    'l', 'I', '|', 'i' -> '1'
                    'S', 's' -> '5'
                    'B' -> '8'
                    'Z', 'z' -> '2'
                    else -> it
                }
            }.joinToString("")
    }

    /** The number in the smallest unit, and whether it was written without decimals. Null when it is no way to write money. */
    fun value(
        number: String,
        decimals: Int,
    ): Pair<Long, Boolean>? {
        val text = number.replace(" ", "").replace("'", ",")
        val point = text.indexOfLast { it == '.' || it == ',' }
        val behind = if (point < 0) 0 else text.length - point - 1
        val scale = Math.powExact(10L, decimals)
        val whole: String
        val part: String
        when {
            point < 0 || behind == 0 -> {
                whole = text.trimEnd('.', ',')
                part = ""
            }

            // 18.50, and in dinars 18.500; 12.5 happens too.
            behind == decimals || (behind < decimals && behind > 0) -> {
                whole = text.substring(0, point)
                part = text.substring(point + 1).padEnd(decimals, '0')
            }

            behind == 3 -> {
                whole = text
                part = ""
            }

            else -> {
                return null
            }
        }
        val digits = whole.filter(Char::isDigit)
        if (digits.length > MOST_DIGITS || !groupsAreThree(whole)) return null
        val value = (digits.ifEmpty { "0" }.toLong() * scale) + (part.ifEmpty { "0" }.toLong())
        return value to part.isEmpty()
    }

    /** 1,890 and 12,345,678 are numbers, 23.12.26 is a day. */
    private fun groupsAreThree(whole: String): Boolean {
        val groups = whole.split('.', ',')
        return groups.size == 1 || (groups.first().length in 1..3 && groups.drop(1).all { it.length == 3 })
    }

    private const val MOST_DIGITS = 9
    private const val JOINED = 5
    private const val REPAIRED = 25
}
