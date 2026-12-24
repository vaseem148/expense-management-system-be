package masroof.service.demo

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.demo.Replies
import masroof.core.expense.Role
import masroof.service.Categories
import masroof.service.TestClock
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.again
import masroof.service.claim
import masroof.service.does
import masroof.service.handsIn
import masroof.service.hasReceipt
import masroof.service.isFine
import masroof.service.ride
import masroof.service.service
import masroof.service.signedInAs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** The visitor does one thing, and the colleagues do the rest. */
class ColleaguesTest :
    StringSpec({
        val store = autoClose(TestDatabase.create())

        "a clean claim is approved after half a minute, and paid some minutes later" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = karim.handsIn().id
                timeGoesBy(29.seconds)
                karim.claim(id).state shouldBe ClaimState.submitted
                timeGoesBy(1.seconds)
                val approved = karim.claim(id)
                approved.state shouldBe ClaimState.approved
                val last = approved.history.last()
                last.kind shouldBe HistoryKind.manager_approved
                last.by
                    .shouldNotBeNull()
                    .name.en shouldBe "Noura Al Falasi"

                timeGoesBy(2.minutes)
                karim.claim(id).state shouldBe ClaimState.in_payment
                timeGoesBy(2.minutes)
                val paid = karim.claim(id)
                paid.state shouldBe ClaimState.paid
                paid.history
                    .last()
                    .by
                    .shouldNotBeNull()
                    .name.en shouldBe "Meera Pillai"
            }
        }

        "a claim with a warning comes back once with a question" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = karim.handsIn(karim.dearRoom(fils = 120_000)).id
                timeGoesBy(30.seconds)
                val asked = karim.claim(id)
                asked.state shouldBe ClaimState.changes_requested
                asked.history.last().text shouldBe "Was there no cheaper room near the client? One sentence is enough."

                // It lies with the visitor as long as the visitor likes.
                timeGoesBy(1.hours)
                val later = karim.again()
                later.claim(id).state shouldBe ClaimState.changes_requested
                later.does(ClaimAction.submit, id).isFine()
                timeGoesBy(30.seconds)
                later.claim(id).state shouldBe ClaimState.approved
            }
        }

        "above the threshold finance follows after the manager" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = karim.handsIn(karim.dearRoom(fils = 520_000)).id
                timeGoesBy(30.seconds)
                karim.does(ClaimAction.submit, id).isFine()
                timeGoesBy(30.seconds)
                karim.claim(id).state shouldBe ClaimState.finance_review
                timeGoesBy(30.seconds)
                karim.claim(id).state shouldBe ClaimState.approved
            }
        }

        "what was taken back in the meantime stays with its owner" {
            service(store) {
                val karim = visitor(Role.employee)
                val id = karim.handsIn().id
                karim.does(ClaimAction.withdraw, id).isFine()
                timeGoesBy(5.minutes)
                karim.claim(id).state shouldBe ClaimState.draft
            }
        }

        "a server that starts again in between forgets nobody" {
            val clock = TestClock()
            var handedIn: Pair<Uuid, Uuid>? = null
            service(store, clock) { handedIn = visitor(Role.employee).let { it.id to it.handsIn().id } }
            val (person, id) = handedIn!!
            service(store, clock) {
                timeGoesBy(30.seconds)
                val claim = signedInAs(person).claim(id)
                claim.state shouldBe ClaimState.approved
                claim.history.map { it.kind } shouldContainExactly
                    listOf(HistoryKind.created, HistoryKind.submitted, HistoryKind.manager_approved)
            }
        }

        "nobody decides for a manager, but the team answers" {
            service(store, worlds = VisitorWorlds()) {
                val waiting = visitor(Role.manager).let { it to it.approvals() }.also { (_, claims) -> claims.shouldNotBeEmpty() }
                timeGoesBy(1.hours)
                val omar = waiting.first.again()
                omar.approvals() shouldContainExactlyInAnyOrder waiting.second

                val (first, second) = waiting.second
                omar.does(ClaimAction.request_changes, first, "Which project was this for?").isFine()
                omar.does(ClaimAction.approve, second).isFine()
                timeGoesBy(30.seconds)
                val answered = omar.claim(first)
                answered.state shouldBe ClaimState.submitted
                answered.history.takeLast(2).map { it.kind to it.text } shouldContainExactly
                    listOf(HistoryKind.commented to Replies.ANSWER, HistoryKind.submitted to "")
                omar.approvals() shouldContain first
                timeGoesBy(10.minutes)
                omar.claim(second).state shouldBe ClaimState.paid
                omar.claim(first).state shouldBe ClaimState.submitted
            }
        }

        "nobody decides or pays for finance, except where it is about the own money" {
            service(store, worlds = VisitorWorlds()) {
                val sofia = visitor(Role.finance)
                val waiting = sofia.approvals()
                waiting.shouldNotBeEmpty()
                sofia.does(ClaimAction.approve, waiting.first()).isFine()
                val own = sofia.handsIn(sofia.dearRoom(fils = 520_000)).id
                timeGoesBy(30.seconds)
                sofia.does(ClaimAction.submit, own).isFine()
                timeGoesBy(10.minutes)
                sofia.claim(waiting.first()).state shouldBe ClaimState.approved
                sofia.approvals() shouldContain waiting.last()
                val paid = sofia.claim(own)
                paid.state shouldBe ClaimState.paid
                paid.history
                    .last { it.kind == HistoryKind.finance_approved }
                    .by
                    .shouldNotBeNull()
                    .name.en shouldBe "Huda Nasser"
            }
        }
    })

private suspend fun Visitor.dearRoom(fils: Long) =
    ride(
        fils = fils,
        shop = "Harbour Rooms",
        categoryId = Categories.hotel,
        receiptId = hasReceipt(),
        justification = "A trade fair was on.",
    )
