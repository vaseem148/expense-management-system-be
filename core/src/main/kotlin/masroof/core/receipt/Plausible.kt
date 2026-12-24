package masroof.core.receipt

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** What speaks for and against a value whoever read it. The numbers are added to the confidence that the reader has by itself. */
internal object Plausible {
    const val TRN_DIGITS = 15
    private const val USUAL_AGE = 60
    private const val OLD = 300

    /** The clock of a till can be a few hours ahead, not more; and nobody hands in receipts of last year. */
    fun day(
        day: LocalDate,
        today: LocalDate,
    ): Int {
        val age = day.daysUntil(today)
        return when {
            age < -1 -> -45
            age in 0..USUAL_AGE -> 14
            age > OLD -> -20
            else -> 0
        }
    }

    /** Those that were given out so far begin with 100, and nearly all end with 00003. */
    fun trn(digits: String): Int {
        var score = 0
        if (digits.length != TRN_DIGITS) score -= 35
        if (digits.startsWith("100")) score += 6 else score -= 15
        if (digits.endsWith("00003")) score += 6
        return score
    }
}
