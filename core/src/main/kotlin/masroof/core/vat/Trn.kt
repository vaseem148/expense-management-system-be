package masroof.core.vat

/**
 * A tax registration number of the UAE: 15 digits. The Federal Tax Authority has published no check digit, so more than the form cannot be
 * checked without asking the authority.
 */
object Trn {
    /** The number without spaces and dashes when it has the right form, else null. */
    fun of(text: String): String? =
        text
            .filterNot { it.isWhitespace() || it == '-' || it == '.' }
            .map { if (it.isDigit()) it.digitToInt().toString() else it.toString() }
            .joinToString("")
            .takeIf { form.matches(it) }

    private val form = Regex("[0-9]{15}")
}
