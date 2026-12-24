package masroof.service.claim

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.service.Reply
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.api.Claim
import masroof.service.api.ClaimActionRequest
import masroof.service.api.Client
import masroof.service.api.DemoSignIn
import masroof.service.api.ExpenseSummary
import masroof.service.api.Home
import masroof.service.api.NewClaim
import masroof.service.api.NewPayment
import masroof.service.api.Page
import masroof.service.api.Payment
import masroof.service.api.PaymentAction
import masroof.service.api.PaymentActionRequest
import masroof.service.api.ProblemCode
import masroof.service.api.RefreshRequest
import masroof.service.api.Session
import masroof.service.api.SettleHow
import masroof.service.api.SettleRequest
import masroof.service.claim
import masroof.service.collects
import masroof.service.db.PaymentClaimTable
import masroof.service.does
import masroof.service.expense
import masroof.service.handsIn
import masroof.service.isFine
import masroof.service.owes
import masroof.service.ride
import masroof.service.service
import masroof.service.spends
import masroof.service.together
import masroof.service.unchanged
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/**
 * Two people press at the same moment, or one person twice. Each of these runs many rounds with real threads and a real database, because
 * such a mistake shows itself only now and then.
 */
class TogetherTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "approve and withdraw: one of them wins, and the history tells which" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                rounds { round ->
                    val claim = karim.handsIn(ride(100L + round, shop = "Taxi $round"))
                    val replies =
                        together(
                            { noura.act(ClaimAction.approve, claim) },
                            { karim.act(ClaimAction.withdraw, claim) },
                            swapped =
                                round % 2 == 0,
                        )
                    replies.map(Reply::status) shouldContainExactlyInAnyOrder listOf(200, 409)
                    val after = karim.claim(claim.id)
                    val approved = replies[0].status == 200
                    after.state shouldBe if (approved) ClaimState.approved else ClaimState.draft
                    after.history.map { it.kind }.drop(2) shouldContainExactly
                        listOf(if (approved) HistoryKind.manager_approved else HistoryKind.withdrawn)
                }
            }
        }

        "approve twice: it is approved once" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                rounds { round ->
                    val claim = karim.handsIn(ride(200L + round, shop = "Taxi $round"))
                    val press = suspend { noura.act(ClaimAction.approve, claim) }
                    together(press, press).map(Reply::status) shouldContainExactlyInAnyOrder listOf(200, 409)
                    karim.claim(claim.id).history.count { it.kind == HistoryKind.manager_approved } shouldBe 1
                }
            }
        }

        "handing in while an expense changes: nobody approves something else than was handed in" {
            service(store) {
                val karim = visitor(Role.employee)
                rounds { round ->
                    // Small sums: all rounds together stay below what taxis may cost in a day, or the rules would ask for a reason.
                    val taxi = karim.spends(ride(100, shop = "Taxi $round"))
                    val claim = karim.collects(taxi)
                    val dearer = karim.expense(taxi.id).unchanged().copy(amount = Money.aed(400))
                    val (submitted, changed) =
                        together(
                            { karim.act(ClaimAction.submit, claim) },
                            { karim.put("/expenses/${taxi.id}", dearer) },
                            swapped =
                                round % 2 == 0,
                        )
                    listOf(submitted.status, changed.status) shouldContainExactlyInAnyOrder listOf(200, 409)
                    val after = karim.claim(claim.id)
                    if (submitted.status == 200) {
                        changed.problem.code shouldBe ProblemCode.wrong_state
                        after.total shouldBe Money.aed(100)
                    } else {
                        submitted.problem.code shouldBe ProblemCode.stale
                        after.state shouldBe ClaimState.draft
                        after.total shouldBe Money.aed(400)
                    }
                }
            }
        }

        "the same expense into two claims: it is in one" {
            service(store) {
                val karim = visitor(Role.employee)
                rounds { round ->
                    val taxi = karim.spends(ride(1_500, shop = "Taxi $round"))
                    val press = suspend { karim.post("/claims", NewClaim("Round $round", listOf(taxi.id))) }
                    val replies = together(press, press)
                    replies.map(Reply::status) shouldContainExactlyInAnyOrder listOf(201, 409)
                    replies.single { it.status == 409 }.problem.code shouldBe ProblemCode.already_claimed
                }
            }
        }

        "two batches with the same claims: each claim is paid once, and nobody waits for ever" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val tomas = karim.colleague(Role.admin)
                rounds { round ->
                    val his = karim.handsIn(ride(100L + round, shop = "Taxi $round"))
                    val hers = tomas.handsIn(ride(200L + round, shop = "Tram $round"))
                    listOf(his, hers).forEach { noura.does(ClaimAction.approve, it.id).isFine() }
                    // The same two people, named the other way round: without one order of locks this ends in a deadlock.
                    val replies =
                        together(
                            { meera.post("/payments", NewPayment(listOf(his.id, hers.id))) },
                            { meera.post("/payments", NewPayment(listOf(hers.id, his.id))) },
                        )
                    replies.map(Reply::status) shouldContainExactlyInAnyOrder listOf(201, 409)
                    replies.single { it.status == 409 }.problem.code shouldBe ProblemCode.wrong_state
                    val live =
                        store.read {
                            PaymentClaimTable
                                .selectAll()
                                .where {
                                    (PaymentClaimTable.claimId eq his.id) and
                                        (PaymentClaimTable.live eq true)
                                }.count()
                        }
                    live shouldBe 1

                    val batch = replies.single { it.status == 201 }.body<Payment>()
                    val ends =
                        together(
                            {
                                meera.closing(
                                    batch,
                                    PaymentActionRequest(PaymentAction.paid, LocalDate(2026, 12, 24), "", batch.version),
                                )
                            },
                            {
                                meera.closing(
                                    batch,
                                    PaymentActionRequest(PaymentAction.cancel, null, "Wrong month", batch.version),
                                )
                            },
                            swapped = round % 2 == 0,
                        )
                    ends.map(Reply::status) shouldContainExactlyInAnyOrder listOf(200, 409)
                    karim.claim(his.id).state shouldBe if (ends[0].status == 200) ClaimState.paid else ClaimState.approved
                }
            }
        }

        "somebody transfers what they owe while a payment keeps it back: it is paid once" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                rounds { round ->
                    val debt = karim.owes(50)
                    val claim = karim.handsIn(ride(100L + round, shop = "Taxi $round"))
                    noura.does(ClaimAction.approve, claim.id).isFine()
                    val (transferred, payment) =
                        together(
                            { meera.post("/repayments/$debt/settle", SettleRequest(SettleHow.transferred, "", version = 1)) },
                            { meera.post("/payments", NewPayment(listOf(claim.id))) },
                            swapped = round % 2 == 0,
                        )
                    val keptBack =
                        payment
                            .isFine(201)
                            .body<Payment>()
                            .lines
                            .single()
                            .deducted
                    keptBack shouldBeIn listOf(Money.aed(0), Money.aed(50))
                    transferred.status shouldBe if (keptBack == Money.aed(0)) 200 else 409
                    karim
                        .get("/home")
                        .body<Home>()
                        .mine.owed.count shouldBe 0
                }
            }
        }

        "the same offline expense twice at once: one expense" {
            service(store) {
                val karim = visitor(Role.employee)
                rounds { round ->
                    val taxi = ride(100L + round, shop = "Taxi $round")
                    // Two tabs with the same queue, each with a key of its own.
                    together({ karim.post("/expenses", taxi) }, { karim.post("/expenses", taxi) })
                        .map(Reply::status) shouldContainExactlyInAnyOrder listOf(200, 201)
                    // The same request, sent again before the first answer was there.
                    val tram = ride(100L + round, shop = "Tram $round")
                    val key = Uuid.random()
                    val same = together({ karim.post("/expenses", tram, key) }, { karim.post("/expenses", tram, key) })
                    same.map(Reply::status) shouldContainExactly listOf(201, 201)
                    same.map(Reply::text).distinct().size shouldBe 1
                }
                karim.get("/expenses").body<Page<ExpenseSummary>>().total shouldBe 2 * ROUNDS
            }
        }

        "twelve people hand in at once: twelve numbers in a row" {
            service(TestDatabase.create()) {
                val claims =
                    List(4) { visitor(Role.employee) }.flatMap { karim ->
                        listOf(karim, karim.colleague(Role.finance), karim.colleague(Role.admin)).map {
                            it to
                                it.collects(it.spends())
                        }
                    }
                val replies = together(claims.map { (owner, claim) -> suspend { owner.act(ClaimAction.submit, claim) } })
                replies.map { it.isFine().body<Claim>().number } shouldContainExactlyInAnyOrder
                    (1..claims.size).map { "C-2026-" + it.toString().padStart(5, '0') }
            }
        }

        "two tabs refresh at once: both stay signed in" {
            service(TestDatabase.create()) {
                var token =
                    nobody
                        .post("/auth/demo", DemoSignIn(Role.employee, Client.native))
                        .body<Session>()
                        .refreshToken
                rounds {
                    val refresh = suspend { nobody.post("/auth/refresh", RefreshRequest(token)) }
                    val replies = together(refresh, refresh)
                    replies.map(Reply::status) shouldContainExactly listOf(200, 200)
                    token = replies.last().body<Session>().refreshToken
                }
            }
        }
    })

/** The rides are so cheap that all rounds together stay under what a taxi may cost on one day. */
private const val ROUNDS = 25

private suspend fun rounds(round: suspend (Int) -> Unit) = repeat(ROUNDS) { round(it) }

private suspend fun Visitor.act(
    action: ClaimAction,
    seen: Claim,
): Reply = post("/claims/${seen.id}/actions", ClaimActionRequest(action, "", seen.version))

private suspend fun Visitor.closing(
    batch: Payment,
    how: PaymentActionRequest,
): Reply = post("/payments/${batch.id}/actions", how)
