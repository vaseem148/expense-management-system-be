package masroof.core.demo

import kotlinx.datetime.LocalDate
import masroof.core.calendar.Holidays
import masroof.core.money.Money
import masroof.core.money.Rates
import masroof.core.rule.RuleBook
import kotlin.time.Instant

/** What of the program a story has to respect: its rules, its calendar and its rates. */
class Ground(
    val rules: RuleBook,
    val holidays: Holidays,
    val rates: Rates,
    /** Above this sum finance approves too. */
    val financeAbove: Money,
)

/**
 * Seventh Dune Consulting, the company of the demo, as a pure function of a seed, a first day and a moment. Forty people buy things, collect
 * receipts, hand in claims, ask and answer, get their money back. What has happened stays as it is: the books of a later moment are the same books,
 * only with more in them. So a server that has slept writes what is missing, and one that is awake lives from minute to minute, both in the same way.
 */
class Story(
    private val seed: Long,
    private val firstDay: LocalDate,
    private val ground: Ground,
) {
    fun booksAt(now: Instant): Books = Telling(seed, firstDay, ground, now).books()

    companion object {
        /** Goes up when the story changes, so that a database with the old one is written again. */
        const val VERSION = 2
    }
}
