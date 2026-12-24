package masroof.service.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import masroof.core.calendar.Dubai
import masroof.core.calendar.UaeHolidays
import masroof.core.demo.Books
import masroof.core.demo.DemoPerson
import masroof.core.demo.Ground
import masroof.core.demo.Story
import masroof.core.money.Money
import masroof.service.db.ActivityTable
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.CompanyTable
import masroof.service.db.DemoStateTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PaymentLineTable
import masroof.service.db.Store
import masroof.service.expense.ruleBookOf
import masroof.service.money.DailyRates
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.measureTimedValue
import kotlin.uuid.Uuid

/**
 * Seventh Dune Consulting in the database. The first start writes the twelve months behind it, one person after the other in a transaction of its
 * own: the server answers from the first second, and one that is stopped in the middle goes on where it was. After that `goOn` writes what has
 * happened since the last time, whether that was four minutes ago or, because the server was asleep, four days.
 */
class DemoCompany(
    private val store: Store,
    private val clock: Clock,
) {
    private class State(
        val firstDay: LocalDate,
        val livedUntil: Instant,
        val isFinished: Boolean,
    )

    private val log = LoggerFactory.getLogger(DemoCompany::class.java)

    /** The books that stand in the database, so that the past is not worked out again every time. */
    private var known: Pair<Instant, Books>? = null

    /** The next piece of work. @return when to call again. */
    suspend fun goOn(): Instant {
        val state = store.read { state() } ?: return begin()
        val books = booksAt(state.firstDay, state.livedUntil)
        return if (state.isFinished) live(state, books) else writeNext(books)
    }

    // ---------------------------------------------------------------- the past

    /** Everybody, their cards and budgets, and all claims and payments with their numbers: what other rows refer to. */
    private suspend fun begin(): Instant {
        val now = clock.now()
        val today = Dubai.today(clock)
        val firstDay = LocalDate(today.year, today.month, 1).minus(MONTHS, DateTimeUnit.MONTH)
        val books = booksAt(firstDay, now)
        store.write {
            forgetDemoCompany(books.people.map(DemoPerson::id))
            DemoStateTable.insert {
                it[id] = 1
                it[story] = Story.VERSION
                it[seed] = SEED
                it[DemoStateTable.firstDay] = firstDay
                it[livedUntil] = now
            }
            val writer = BooksWriter(this, COMPANY_WORLD)
            writer.people(books)
            writer.claims(books.claims)
            writer.batches(books.batches)
        }
        log.info("The demo company begins on {}", firstDay)
        return now
    }

    private suspend fun writeNext(books: Books): Instant {
        val now = clock.now()
        store.write {
            val writer = BooksWriter(this, COMPANY_WORLD)
            val people = books.people.map(DemoPerson::id)
            val written =
                ExpenseTable
                    .select(ExpenseTable.ownerId)
                    .where { ExpenseTable.ownerId inList people }
                    .withDistinct()
                    .map { it[ExpenseTable.ownerId] }
                    .toSet()
            val owners = books.expenses.map { it.facts.ownerId }.toSet()
            val next = people.firstOrNull { it in owners && it !in written }
            when {
                next != null -> {
                    writer.things(books, setOf(next))
                }

                isWithoutLines() -> {
                    writer.money(books)
                }

                else -> {
                    val numbers =
                        PaymentBatchTable.select(PaymentBatchTable.id, PaymentBatchTable.number).associate {
                            it[PaymentBatchTable.id] to
                                it[PaymentBatchTable.number]
                        }
                    writer.activity(books.activity, numbers)
                    DemoStateTable.update { it[finishedAt] = now }
                    log.info("The demo company is complete: {} expenses in {} claims", books.expenses.size, books.claims.size)
                }
            }
        }
        return now
    }

    private fun JdbcTransaction.isWithoutLines(): Boolean =
        PaymentLineTable
            .select(PaymentLineTable.batchId)
            .where { PaymentLineTable.worldId eq COMPANY_WORLD }
            .limit(1)
            .empty()

    // ---------------------------------------------------------------- the present

    private suspend fun live(
        state: State,
        before: Books,
    ): Instant {
        val now = clock.now()
        if (now <= state.livedUntil) return state.livedUntil + PAUSE
        val (after, took) = measureTimedValue { work(state.firstDay, now) }
        val isMine =
            store.write {
                // Whoever comes second, because two servers run for a moment, finds that somebody has been there.
                val moved = DemoStateTable.update({ DemoStateTable.livedUntil eq state.livedUntil }) { it[livedUntil] = now }
                if (moved == 1) BooksWriter(this, COMPANY_WORLD).goOn(before, after)
                moved == 1
            }
        known = if (isMine) now to after else null
        // On a slow computer the story must not become the main thing that it does.
        return now + maxOf(PAUSE, took * MOST_OF_THE_TIME)
    }

    private suspend fun booksAt(
        firstDay: LocalDate,
        moment: Instant,
    ): Books = known?.takeIf { it.first == moment }?.second ?: work(firstDay, moment).also { known = moment to it }

    private suspend fun work(
        firstDay: LocalDate,
        moment: Instant,
    ): Books {
        val ground = store.read { groundOf(COMPANY_WORLD) }
        return Story(SEED, firstDay, ground).booksAt(moment)
    }

    /** Null when there is nothing yet, or an older story. */
    private fun JdbcTransaction.state(): State? =
        DemoStateTable
            .selectAll()
            .singleOrNull { it[DemoStateTable.story] == Story.VERSION && it[DemoStateTable.seed] == SEED }
            ?.let { State(it[DemoStateTable.firstDay], it[DemoStateTable.livedUntil], it[DemoStateTable.finishedAt] != null) }

    companion object {
        const val SEED = 148L
        private const val MONTHS = 12
        private val PAUSE = 4.minutes

        /** The pause is so many times as long as the work before it. */
        private const val MOST_OF_THE_TIME = 30
    }
}

/** What the engine has to know of a world: its rules, the calendar, the rates, and from which sum on finance looks at a claim. */
internal fun JdbcTransaction.groundOf(worldId: Uuid): Ground =
    Ground(
        ruleBookOf(worldId),
        UaeHolidays.calendar,
        DailyRates,
        Money.aed(CompanyTable.select(CompanyTable.financeAboveFils).single()[CompanyTable.financeAboveFils]),
    )
