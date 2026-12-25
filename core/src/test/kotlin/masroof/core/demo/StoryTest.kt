package masroof.core.demo

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.shouldBeBetween
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import masroof.core.calendar.Dubai
import masroof.core.calendar.Quarter
import masroof.core.claim.ClaimState
import masroof.core.rule.Severity
import masroof.core.vat.VatStatus
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private val firstDay = LocalDate(2025, 12, 1)

private fun story(seed: Long = 148) = Story(seed, firstDay, ground)

private fun moment(
    day: String,
    hour: Int = 15,
): Instant = Dubai.startOf(LocalDate.parse(day)) + hour.hours

class StoryTest :
    StringSpec({
        "the same seed and the same moment give the same books, another seed gives others" {
            val now = moment("2026-12-24")
            val books = story().booksAt(now)
            val again = story().booksAt(now)
            books.claims shouldBe again.claims
            books.expenses shouldBe again.expenses
            books.payments shouldBe again.payments
            books.activity shouldBe again.activity
            story(149).booksAt(now).claims.map(DemoClaim::id) shouldNotBe books.claims.map(DemoClaim::id)
        }

        // A Monday morning, a Saturday, the last hour of a year and the first of the next, Ramadan, the holidays of Eid, August.
        "at every moment the books are whole" {
            val moments =
                listOf(
                    moment("2025-12-01", 9),
                    moment("2025-12-20"),
                    moment("2026-01-01", 0),
                    moment("2026-02-28", 23),
                    moment("2026-03-20"),
                    moment("2026-08-17", 10),
                    moment("2026-12-31", 23) + 59.minutes,
                    moment("2027-01-01", 0),
                    moment("2027-04-05", 9),
                )
            for (now in moments) {
                withClue(now) {
                    val books = story().booksAt(now)
                    val people = books.people.map(DemoPerson::id).toSet()
                    val claims = books.claims.associateBy(DemoClaim::id)
                    people.size shouldBe 40
                    books.expenses.map { it.facts.id }.let { it.toSet().size shouldBe it.size }
                    books.payments.map { it.bankReference }.let { it.toSet().size shouldBe it.size }
                    books.activity.map(DemoActivity::id).let { it.toSet().size shouldBe it.size }
                    books.activity.filter { it.at > now }.shouldBeEmpty()
                    books.expenses.filter { it.facts.capturedAt > now }.shouldBeEmpty()
                    // What is handed in was allowed by the rules, and every warning has an answer.
                    val handedIn = books.expenses.filter { it.facts.claim?.submittedAt != null }
                    handedIn.filter { expense -> expense.findings.any { it.severity == Severity.stop } }.shouldBeEmpty()
                    handedIn
                        .filter { expense ->
                            expense.findings.any { it.severity == Severity.warn } &&
                                expense.facts.justification.isEmpty()
                        }.shouldBeEmpty()
                    // Every payment has a receipt that belongs to the same person, or none.
                    val expenses = books.expenses.associateBy { it.facts.id }
                    books.payments
                        .mapNotNull { payment ->
                            payment.facts.expenseId?.let { payment to expenses.getValue(it) }
                        }.forEach { (payment, expense) ->
                            expense.facts.ownerId shouldBe payment.facts.holderId
                            expense.facts.transactionId shouldBe payment.facts.id
                        }
                    // A payment pays what was approved, and never more is kept back than there is.
                    for (batch in books.batches) {
                        for (line in batch.lines) {
                            (line.deducted <= line.gross) shouldBe true
                            line.claims.forEach { (id, _) ->
                                claims.getValue(id).ownerId shouldBe line.personId
                                claims.getValue(id).ownerId shouldNotBe batch.createdBy
                                claims.getValue(id).state shouldBe
                                    if (batch.closed == null) ClaimState.in_payment else ClaimState.paid
                            }
                        }
                    }
                }
            }
        }

        "what has happened stays: a later moment only goes on" {
            val early = story().booksAt(moment("2026-10-14", 11))
            for (later in listOf(10.minutes, 5.hours, 3.days, 40.days)) {
                withClue(later) {
                    val late = story().booksAt(moment("2026-10-14", 11) + later)
                    late.expenses.map { it.facts.id } shouldContainAll early.expenses.map { it.facts.id }
                    late.payments.map { it.bankReference } shouldContainAll early.payments.map { it.bankReference }
                    late.activity shouldContainAll early.activity
                    val then = late.claims.associateBy(DemoClaim::id)
                    early.claims.filter { it.state != ClaimState.draft }.forAll { claim ->
                        then.getValue(claim.id).history.take(claim.history.size) shouldBe claim.history
                    }
                }
            }
        }

        // As the server tells it: the story begins a year before the first day of this month.
        "whenever the server starts there is something of everything" {
            for (day in listOf("2026-02-03", "2026-04-20", "2026-06-30", "2026-08-16", "2026-10-09", "2026-12-24")) {
                withClue(day) {
                    val today = LocalDate.parse(day)
                    val begin = LocalDate(today.year, today.month, 1).minus(12, DateTimeUnit.MONTH)
                    val books = Story(148, begin, ground).booksAt(moment(day, 11))
                    val states = books.claims.groupingBy(DemoClaim::state).eachCount()
                    withClue(states) {
                        // For some hours finance may have looked at everything, or paid it, and once in a while no question is open.
                        val none = ClaimState.entries - states.keys
                        (none - ClaimState.finance_review - ClaimState.approved - ClaimState.changes_requested).shouldBeEmpty()
                        none.size shouldBeLessThan 3
                    }
                    val handedIn = books.expenses.filter { it.facts.claim?.submittedAt != null }
                    (handedIn.count { it.findings.isNotEmpty() }.toDouble() / handedIn.size).shouldBeBetween(0.06, 0.14, 0.0)
                    val open = books.payments.filter { it.match == null && !it.facts.isPrivate }
                    open.filter { it.candidates.isEmpty() }.shouldNotBeEmpty()
                    open.filter { it.candidates.isNotEmpty() }.shouldNotBeEmpty()
                    books.payments.filter { it.match?.by != null }.shouldNotBeEmpty()
                    books.repayments.filter { it.kept == null }.shouldNotBeEmpty()
                    books.repayments.filter { it.kept != null }.shouldNotBeEmpty()
                    // Of the quarter before finance has decided everything as soon as its return is due.
                    val quarters = Quarter.of(today).let { listOf(it.previous(), it) }
                    val seen =
                        books.expenses
                            .filter { Quarter.of(it.facts.spentOn) in quarters }
                            .map { it.vat.status }
                            .toSet()
                    seen shouldBe VatStatus.entries.toSet()
                }
            }
        }
    })
