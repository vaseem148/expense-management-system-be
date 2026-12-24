package masroof.service.demo

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.demo.Story
import masroof.service.TestClock
import masroof.service.TestDatabase
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.DemoStateTable
import masroof.service.db.ExpenseTable
import masroof.service.db.FindingTable
import masroof.service.db.ReceiptTable
import masroof.service.db.Store
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Duration.Companion.days
import kotlin.time.measureTime

private suspend fun DemoCompany.finish(store: Store): Int {
    var pieces = 0
    while (store.read { DemoStateTable.selectAll().singleOrNull()?.get(DemoStateTable.finishedAt) } == null) {
        goOn()
        pieces++
    }
    return pieces
}

class DemoCompanyTest :
    StringSpec({
        "the company is written in pieces, within a minute, and everything of the story is there" {
            TestDatabase.create().use { store ->
                val clock = TestClock()
                val company = DemoCompany(store, clock)
                val time = measureTime { company.finish(store) }
                (time.inWholeSeconds.toInt()) shouldBeLessThan 60
                val ground = store.read { groundOf(COMPANY_WORLD) }
                val books = Story(DemoCompany.SEED, LocalDate(2025, 12, 1), ground).booksAt(clock.now())
                store.read {
                    ClaimTable.selectAll().associate { it[ClaimTable.id] to it[ClaimTable.state] } shouldBe
                        books.claims.associate { it.id to it.state }
                    ExpenseTable.selectAll().count() shouldBe books.expenses.size.toLong()
                    ReceiptTable.selectAll().count() shouldBe books.expenses.count { it.paper != null }.toLong()
                    FindingTable.selectAll().count() shouldBe books.expenses.sumOf { it.findings.size }.toLong()
                    CardTransactionTable.selectAll().count() shouldBe books.payments.size.toLong()
                }
            }
        }

        "after a sleep of days it is as if the server had been awake" {
            TestDatabase.create().use { store ->
                val clock = TestClock()
                val company = DemoCompany(store, clock)
                company.finish(store)
                clock.advance(9.days)
                val time = measureTime { company.goOn() }
                (time.inWholeSeconds.toInt()) shouldBeLessThan 30
                val ground = store.read { groundOf(COMPANY_WORLD) }
                val books = Story(DemoCompany.SEED, LocalDate(2025, 12, 1), ground).booksAt(clock.now())
                store.read {
                    ClaimTable.selectAll().associate { it[ClaimTable.id] to it[ClaimTable.state] } shouldBe
                        books.claims.associate { it.id to it.state }
                    ExpenseTable.selectAll().associate { it[ExpenseTable.id] to it[ExpenseTable.claimId] } shouldBe
                        books.expenses.associate { it.facts.id to it.facts.claim?.claimId }
                    CardTransactionTable.selectAll().associate {
                        it[CardTransactionTable.id] to it[CardTransactionTable.expenseId]
                    } shouldBe
                        books.payments.associate { it.facts.id to it.facts.expenseId }
                }
            }
        }
    })
