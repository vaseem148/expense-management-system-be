package masroof.core.demo

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.calendar.Dubai
import masroof.core.claim.ClaimState
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.core.rule.Severity
import masroof.core.vat.VatStatus
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlin.uuid.Uuid

private val worldId = Uuid.parse("01a2a7ec-2200-7000-8000-00000000abcd")

/** A working day, a Saturday, the ends of months and of a year, Ramadan, the days off of Eid; at night, in the morning, and late. */
private val moments: List<Instant> =
    listOf(
        "2026-12-24",
        "2026-12-26",
        "2026-12-31",
        "2027-01-01",
        "2026-02-28",
        "2026-03-01",
        "2026-03-20",
        "2026-06-30",
        "2026-08-30",
    ).flatMap { day -> listOf(0, 3, 9, 23).map { hour -> Dubai.startOf(LocalDate.parse(day)) + hour.hours } }

private fun everywhere(test: (Role, Instant, SmallWorld) -> Unit) {
    for (now in moments) {
        for (role in Role.entries) withClue("$role at $now") { test(role, now, SmallWorld(worldId, role, now, ground)) }
    }
}

class SmallWorldTest :
    StringSpec({
        "every role has something of its own to do, whenever it comes" {
            everywhere { _, now, world ->
                val books = world.books()
                val mine = books.claims.filter { it.ownerId == world.visitor }
                mine.map(DemoClaim::state) shouldContainAll
                    (ClaimState.entries - ClaimState.submitted - ClaimState.finance_review)
                mine.count { it.state == ClaimState.submitted || it.state == ClaimState.finance_review }.shouldBeOneOrTwo()

                // The draft is almost ready: nothing stops it, and one line needs a word.
                val draft = mine.single { it.state == ClaimState.draft }
                val inDraft = books.expenses.filter { it.facts.claim?.claimId == draft.id }
                inDraft.flatMap(DemoExpense::findings).filter { it.severity == Severity.stop }.shouldBeEmpty()
                inDraft.filter { line ->
                    line.findings.any { it.severity == Severity.warn } && line.facts.justification.isEmpty()
                } shouldHaveSize
                    1

                val loose = books.expenses.filter { it.facts.ownerId == world.visitor && it.facts.claim == null }
                loose.shouldNotBeEmpty()
                val open = books.payments.filter { it.facts.holderId == world.visitor && it.match == null && !it.facts.isPrivate }
                open.filter { it.candidates.isNotEmpty() } shouldHaveSize 1
                open.filter { it.candidates.isEmpty() } shouldHaveSize 3
                // The lunch that lies ready as a sample receipt.
                open.map { it.facts.merchant to it.facts.amount } shouldContain ("SAFFRON TABLE REST DUBAI" to Money.aed(462_00))
                books.expenses.filter { it.facts.capturedAt > now }.shouldBeEmpty()
                books.activity.filter { it.at > now }.shouldBeEmpty()
            }
        }

        "a manager, an accountant and an administrator find what their role is for" {
            everywhere { role, _, world ->
                val books = world.books()
                val people = books.people.associateBy(DemoPerson::id)
                val lines = books.expenses.groupBy { it.facts.claim?.claimId }
                val others = books.claims.filter { it.ownerId != world.visitor }

                fun List<DemoClaim>.withWarning() =
                    filter { claim ->
                        lines.getValue(claim.id).any { line -> line.findings.any { it.severity == Severity.warn } }
                    }
                when (role) {
                    Role.employee -> {}

                    Role.manager -> {
                        val waiting =
                            others.filter {
                                it.state == ClaimState.submitted &&
                                    people.getValue(it.ownerId).managerId == world.visitor
                            }
                        waiting shouldHaveSize 6
                        waiting.withWarning() shouldHaveSize 2
                    }

                    Role.finance -> {
                        val waiting = others.filter { it.state == ClaimState.finance_review }
                        waiting shouldHaveSize 3
                        waiting.withWarning() shouldHaveSize 1
                        others.filter { it.state == ClaimState.approved }.shouldNotBeEmpty()
                        books.batches.filter { it.closed == null && it.createdBy == world.visitor }.shouldNotBeEmpty()
                        val approved = others.filter { it.state.isApproved }.map(DemoClaim::id)
                        approved.flatMap(lines::getValue).filter { it.vat.status == VatStatus.review }.shouldNotBeEmpty()
                    }

                    Role.admin -> {
                        others
                            .filter {
                                people
                                    .getValue(
                                        it.ownerId,
                                    ).role == Role.finance && it.state == ClaimState.in_payment
                            }.shouldNotBeEmpty()
                    }
                }
                // Somebody can decide about the own claims of every role.
                val visitor = people.getValue(world.visitor)
                val decides =
                    people.values.filter {
                        it.id != visitor.id &&
                            (it.id == visitor.managerId || it.role == Role.finance)
                    }
                decides.shouldNotBeEmpty()
            }
        }

        "what comes later is new every time, and no rule stops it" {
            val now = moments[2]
            for (role in listOf(Role.employee, Role.admin)) {
                val owner = Uuid.generateV7()
                val errands = (0 until 12).map { SmallWorld(worldId, Role.manager, now, ground).errand(it, role, owner) }
                val expenses = errands.flatMap(SmallWorld.Errand::expenses)
                expenses.map { it.facts.id }.toSet() shouldHaveSize expenses.size
                expenses.map { it.facts.ownerId }.toSet() shouldBe setOf(owner)
                expenses.flatMap(DemoExpense::findings).shouldBeEmpty()
                expenses.map { it.facts.paidWith }.toSet() shouldBe setOf(PaidWith.own_money)
                // One of them is so big that finance has to look at it as well.
                errands.filter { errand -> errand.expenses.sumOf { it.facts.amountAed.amount } > 5_000_00 }.shouldNotBeEmpty()
            }
            val swipes = (0 until 10).map { SmallWorld(worldId, Role.employee, now, ground).swipe(it) }
            swipes.map { it.merchant to it.amount }.toSet() shouldHaveSize 10
        }
    })

private fun Int.shouldBeOneOrTwo() = (this in 1..2) shouldBe true
