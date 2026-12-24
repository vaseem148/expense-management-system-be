package masroof.service.admin

/** Whether the two check digits of an IBAN are right (ISO 13616): with the first four signs at the end and letters as numbers, the rest of a division by 97 is 1. */
internal fun hasRightCheckDigits(iban: String): Boolean =
    (iban.drop(COUNTRY_AND_CHECK) + iban.take(COUNTRY_AND_CHECK))
        .map { it.digitToInt(LETTERS_AND_DIGITS) }
        .fold(0) { rest, value -> (rest * (if (value < TEN) TEN else TEN * TEN) + value) % DIVISOR } == 1

private const val COUNTRY_AND_CHECK = 4
private const val LETTERS_AND_DIGITS = 36
private const val TEN = 10
private const val DIVISOR = 97
