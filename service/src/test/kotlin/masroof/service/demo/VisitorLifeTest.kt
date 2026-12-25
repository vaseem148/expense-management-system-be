package masroof.service.demo

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContainAnyOf
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import masroof.core.claim.ClaimState
import masroof.core.expense.Role
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.again
import masroof.service.api.ClaimSummary
import masroof.service.api.Page
import masroof.service.api.TransactionPage
import masroof.service.api.TransactionState
import masroof.service.db.PersonTable
import masroof.service.db.WorldTable
import masroof.service.isFine
import masroof.service.service
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/** The visitor does nothing at all. */
class VisitorLifeTest :
    StringSpec({
        val store = autoClose(TestDatabase.create())

        "the card is used, and the own claims go their way" {
            service(store, worlds = null) {
                val rana = visitor(Role.employee)
                val open = rana.openPayments()
                val before = rana.claims()
                before.getValue("Client visits") shouldBe ClaimState.submitted
                before.getValue("Riyadh workshop") shouldBe ClaimState.finance_review
                before.getValue("Workshop material") shouldBe ClaimState.approved
                before.getValue("Closing with Falak Insurance") shouldBe ClaimState.in_payment
                timeGoesBy(1.minutes)
                rana.openPayments() shouldHaveSize open.size + 1
                timeGoesBy(9.minutes)
                val after = rana.claims()
                after.getValue("Client visits") shouldNotBe ClaimState.submitted
                after.getValue("Riyadh workshop") shouldNotBe ClaimState.finance_review
                after.getValue("Closing with Falak Insurance") shouldBe ClaimState.paid
                // What is the visitor's own to do stays as it is.
                after.getValue("Abu Dhabi site visit") shouldBe ClaimState.changes_requested
                after.getValue("December client meetings") shouldBe ClaimState.draft
            }
        }

        "a manager gets something new to decide, and finance something new to approve" {
            service(store, worlds = null) {
                val omar = visitor(Role.manager)
                val sofia = visitor(Role.finance)
                val (one, other) = listOf(omar, sofia).map { it.approvals() }
                timeGoesBy(5.minutes)
                omar.approvals() shouldHaveSize one.size + 1
                timeGoesBy(55.minutes)
                sofia.again().approvals().size shouldBe other.size + 2
            }
        }

        "after two days the visit is over, and nothing is left of it" {
            service(store, worlds = null) {
                val over = Role.entries.map { visitor(it) }.map { store.read { worldOf(it.id) } }
                timeGoesBy(47.hours)
                val stays = visitor(Role.manager)
                timeGoesBy(1.hours)
                koin.get<VisitEnds>().forgetAll()
                val worlds = store.read { WorldTable.select(WorldTable.id).map { it[WorldTable.id] } }
                worlds shouldContain store.read { worldOf(stays.id) }
                worlds shouldNotContainAnyOf over
                stays.again().approvals().shouldNotBeEmpty()
                val tables =
                    listOf("person", "claim", "expense", "receipt", "card_transaction", "activity", "repayment", "payment_batch")
                for (table in tables) {
                    val lost = "select count(*) from $table t where not exists (select 1 from world w where w.id = t.world_id)"
                    withClue(table) { store.read { exec(lost) { rows -> rows.next() && rows.getInt(1) == 0 } } shouldBe true }
                }
            }
        }
    })

private fun JdbcTransaction.worldOf(personId: Uuid): Uuid =
    PersonTable.select(PersonTable.worldId).where { PersonTable.id eq personId }.single()[PersonTable.worldId]

private suspend fun Visitor.openPayments(): List<Uuid> =
    get("/cards/transactions?limit=100")
        .isFine()
        .body<TransactionPage>()
        .items
        .filter { it.state == TransactionState.open }
        .map { it.id }

private suspend fun Visitor.claims(): Map<String, ClaimState> =
    get("/claims?limit=100")
        .isFine()
        .body<Page<ClaimSummary>>()
        .items
        .associate { it.title to it.state }
