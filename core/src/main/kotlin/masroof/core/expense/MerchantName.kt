package masroof.core.expense

import java.text.Normalizer

/**
 * The name of a shop, reduced to what stays the same between a receipt, the statement of a bank and the next visit:
 * "Harbour Grill L.L.C.", "HARBOUR GRILL #12 DUBAI" and "SQ *HARBOUR GRILL" all have the key "harbour grill".
 */
object MerchantName {
    const val LONGEST_KEY = 120

    /** The key of a name; empty only when the name has no letter and no digit. */
    fun key(name: String): String {
        val words = words(name)
        val core =
            words
                .filterNot { it in legalForms || it in smallWords }
                .filterIndexed { index, word -> index == 0 || word.any { !it.isDigit() } }
                .dropLastWhile { it in places }
        return core
            .ifEmpty { words }
            .joinToString(" ")
            .take(LONGEST_KEY)
            .trim()
    }

    /** Lower case, no accents, Latin digits, one spelling for each Arabic letter, no payment service in front, no punctuation. */
    internal fun words(name: String): List<String> {
        val plain =
            Normalizer
                .normalize(name, Normalizer.Form.NFKD)
                .replace(marks, "")
                .lowercase()
                .map(::sameLetter)
                .joinToString("")
                .replace("ـ", "")
        val text = plain.replace(paymentService, "").ifBlank { plain }
        return joinSingleLetters(text.split(notInAWord).filter(String::isNotEmpty))
    }

    /** "l", "l", "c" becomes "llc": a legal form with dots is still one, and H&M is "hm" wherever it stands. */
    private fun joinSingleLetters(words: List<String>): List<String> {
        val joined = mutableListOf<String>()
        var lastWasSingle = false
        for (word in words) {
            val single = word.length == 1 && word[0].isLetter()
            if (single && lastWasSingle) joined[joined.lastIndex] += word else joined += word
            lastWasSingle = single
        }
        return joined
    }

    private fun sameLetter(letter: Char): Char =
        when (letter) {
            'ى', 'ی' -> 'ي'
            'ة' -> 'ه'
            'ک' -> 'ك'
            'ٱ' -> 'ا'
            in '٠'..'٩' -> '0' + (letter - '٠')
            in '۰'..'۹' -> '0' + (letter - '۰')
            else -> letter
        }

    private val marks = Regex("\\p{Mn}+")
    private val notInAWord = Regex("[^\\p{L}\\p{N}]+")

    /** "SQ *", "PAYPAL *", "TST* ": who moved the money, not who sold something. */
    private val paymentService = Regex("^\\s*(sq|sqc|paypal|pp|tst|sumup|zettle|iz|ziina|stripe)\\s*\\*\\s*")

    private val legalForms =
        setOf(
            "llc",
            "ltd",
            "limited",
            "inc",
            "corp",
            "gmbh",
            "plc",
            "llp",
            "pjsc",
            "psc",
            "fz",
            "fze",
            "fzco",
            "fzc",
            "fzllc",
            "dmcc",
            "est",
            "co",
            "company",
            "branch",
            "br",
            "ذمم",
            "شمع",
            "شركه",
            "مؤسسه",
            "موسسه",
            "فرع",
        )
    private val smallWords = setOf("the", "and", "no", "و")

    /** Where a card machine stands; banks write it behind the name. */
    private val places =
        setOf(
            "dubai",
            "dxb",
            "abu",
            "dhabi",
            "auh",
            "sharjah",
            "shj",
            "ajman",
            "uae",
            "are",
            "ae",
            "دبي",
            "ابو",
            "ظبي",
            "الشارقه",
        )
}
