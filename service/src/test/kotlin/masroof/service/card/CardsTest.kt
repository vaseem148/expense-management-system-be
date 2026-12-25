package masroof.service.card

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import masroof.core.claim.ClaimState
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.service.Reply
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.CardList
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.Repayment
import masroof.service.api.RepaymentPage
import masroof.service.api.RepaymentState
import masroof.service.api.SettleHow
import masroof.service.api.SettleRequest
import masroof.service.api.TransactionAction
import masroof.service.api.TransactionDetail
import masroof.service.api.TransactionPage
import masroof.service.api.TransactionState
import masroof.service.card
import masroof.service.claimed
import masroof.service.colleagueOfAll
import masroof.service.db.PersonTable
import masroof.service.paid
import masroof.service.service
import masroof.service.signedIn
import masroof.service.spent
import masroof.service.usd
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

private suspend fun Visitor.payments(query: String = ""): TransactionPage = get("/cards/transactions?$query").body()

private suspend fun Visitor.ids(query: String): List<Uuid> = payments(query).items.map { it.id }

private suspend fun Visitor.settle(
    repayment: Repayment,
    how: SettleHow = SettleHow.transferred,
    note: String = "",
    version: Int = repayment.version,
): Reply = post("/repayments/${repayment.id}/settle", SettleRequest(how, note, version))

private suspend fun Visitor.repayments(query: String = ""): RepaymentPage = get("/repayments?$query").body()

private suspend fun ServiceScope.reportsTo(
    personId: Uuid,
    managerId: Uuid?,
) = store.write { PersonTable.update({ PersonTable.id eq personId }) { it[PersonTable.managerId] = managerId } }

class CardsTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "a card shows this month with fees and what has no receipt yet" {
            service(store) {
                val karim = visitor(Role.employee)
                val card = card(karim.id)
                paid(card, usd("100.00"), merchant = "CLOUDNEST.IO", billed = aed("371.20"), fee = aed("7.42"))
                paid(card, aed("50.00"), on = "2026-11-30", postedOn = "2026-12-01")
                val lunch = paid(card, aed("184.00"))
                spent(karim.id, aed("184.00"))
                karim.act(paid(card, aed("20.00"), merchant = "LULU"), TransactionAction.private).status shouldBe 200

                val shown =
                    karim
                        .get("/cards")
                        .body<CardList>()
                        .items
                        .single()
                shown.card.last4 shouldBe "4821"
                // The bank counts everything that was paid in December against the limit, also what was private.
                shown.spent shouldBe aed("582.62")
                shown.monthlyLimit shouldBe aed("20000.00")
                shown.open.count shouldBe 2
                shown.open.total shouldBe aed("428.62")

                val page = karim.payments()
                page.open shouldBe shown.open
                page.total shouldBe 4
                page.items.first { it.id == lunch }.fee shouldBe aed("0")
            }
        }

        "each filter keeps what it says and nothing else" {
            service(store) {
                val karim = visitor(Role.employee)
                val visa = card(karim.id)
                val second = card(karim.id)
                val lunch = paid(visa, aed("184.00"), on = "2026-12-10")
                val hotel = paid(second, aed("950.00"), merchant = "MARINA GRID HTL DXB", on = "2026-12-20")
                val taxi = paid(visa, aed("44.00"), merchant = "HALA TAXI", on = "2026-12-22")
                val private = paid(visa, aed("20.00"), merchant = "LULU 100%_FRESH", on = "2026-12-23")
                spent(karim.id, aed("184.00"), on = "2026-12-10")
                spent(karim.id, aed("44.00"), merchant = "Hala Taxi", paidWith = PaidWith.own_money)
                karim.act(private, TransactionAction.private)

                karim.ids("") shouldContainExactly listOf(private, taxi, hotel, lunch)
                karim.ids("cardId=$second") shouldContainExactly listOf(hotel)
                karim.ids("state=matched") shouldContainExactly listOf(lunch)
                karim.ids("state=private") shouldContainExactly listOf(private)
                karim.ids("suggested=true") shouldContainExactly listOf(taxi)
                karim.ids("suggested=false") shouldContainExactly listOf(hotel)
                karim.ids("from=2026-12-20&to=2026-12-22") shouldContainExactly listOf(taxi, hotel)
                karim.ids("q=marina%20htl") shouldContainExactly listOf(hotel)
                karim.ids("q=100%25_") shouldContainExactly listOf(private)
                karim.ids("q=zebra").shouldBeEmpty()
                val page = karim.payments("q=marina&limit=1")
                page.total shouldBe 1
                page.open.count shouldBe 2
                page.suggested shouldBe 1
                karim.ids("limit=2&page=2") shouldContainExactly listOf(hotel, lunch)
            }
        }

        "everybody sees the cards that concern them" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val tomas = karim.colleague(Role.admin)
                val his = paid(card(karim.id), aed("184.00"))
                val hers = paid(card(noura.id), aed("99.00"))
                val accountants = paid(card(meera.id), aed("12.00"))
                reportsTo(meera.id, null)

                karim.ids("") shouldContainExactly listOf(his)
                noura.ids("scope=team") shouldContainExactly listOf(his)
                noura.ids("") shouldContainExactly listOf(hers)
                meera.ids("scope=company") shouldContainExactlyInAnyOrder listOf(his, hers, accountants)
                tomas.ids("scope=company").size shouldBe 3
                karim
                    .get("/cards")
                    .body<CardList>()
                    .items.size shouldBe 1
                noura
                    .get("/cards")
                    .body<CardList>()
                    .items
                    .map { it.card.holder.id } shouldContainExactly
                    listOf(noura.id, karim.id)
                meera
                    .get("/cards")
                    .body<CardList>()
                    .items.size shouldBe 3

                karim.get("/cards/transactions?scope=team").problem.code shouldBe ProblemCode.forbidden
                karim.get("/cards/transactions?scope=company").problem.code shouldBe ProblemCode.forbidden
                noura.get("/cards/transactions?scope=company").problem.code shouldBe ProblemCode.forbidden
                karim.get("/cards/transactions/$hers").problem.code shouldBe ProblemCode.not_found
                noura.get("/cards/transactions/$accountants").problem.code shouldBe ProblemCode.not_found
                nobody.get("/cards/transactions/$his").problem.code shouldBe ProblemCode.signed_out

                // A manager looks, finance helps.
                noura.payment(his).actions.shouldBeEmpty()
                noura.act(his, TransactionAction.private).problem.code shouldBe ProblemCode.forbidden
                meera.act(his, TransactionAction.private, note = "He told me").status shouldBe 200

                // Another visitor has a company of their own.
                val stranger = visitor(Role.finance)
                stranger.get("/cards/transactions/$his").problem.code shouldBe ProblemCode.not_found
                stranger.act(his, TransactionAction.not_private, version = 2).problem.code shouldBe ProblemCode.not_found
                stranger.ids("scope=company").shouldBeEmpty()
            }
        }

        "in the lists of what is to be done the own things come before those that one can only look at" {
            service(store) {
                val meera = visitor(Role.finance)
                val own = card(meera.colleague(Role.employee).id)
                val sara = colleagueOfAll()
                val shared = paid(card(sara), aed("11.11"), merchant = "OWN FIRST", on = "2026-12-22")
                val old = paid(own, aed("22.22"), merchant = "OWN FIRST", on = "2026-12-01")
                val new = paid(own, aed("33.33"), merchant = "OWN FIRST", on = "2026-12-02")
                val all = "scope=company&q=own%20first"
                meera.ids("$all&state=open") shouldContainExactly listOf(new, old, shared)
                meera.ids("$all&suggested=false") shouldContainExactly listOf(new, old, shared)
                meera.ids(all) shouldContainExactly listOf(shared, new, old)

                signedIn(sara).act(shared, TransactionAction.private).status shouldBe 200
                meera.colleague(Role.employee).act(old, TransactionAction.private).status shouldBe 200
                val owed = meera.repayments("state=open").items.map { it.transactionId }
                owed.first() shouldBe old
                owed shouldContain shared
                // The company is the same for all tests in here.
                signedIn(sara).act(shared, TransactionAction.not_private).status shouldBe 200
            }
        }

        "the shared company is there to look at" {
            service(store) {
                val meera = visitor(Role.finance)
                val sara = colleagueOfAll()
                val payment = paid(card(sara), aed("184.00"))
                val shown = meera.payment(payment)
                shown.transaction.demoShared shouldBe true
                shown.actions.shouldBeEmpty()
                meera.act(payment, TransactionAction.private).problem.code shouldBe ProblemCode.demo_shared
                val karim = meera.colleague(Role.employee)
                karim.get("/cards/transactions/$payment").problem.code shouldBe ProblemCode.not_found
            }
        }

        "what somebody has not handed in stays with them" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val card = card(karim.id)
                val own = paid(card, aed("184.00"))
                val hidden = spent(karim.id, aed("184.00"), paidWith = PaidWith.own_money)
                karim.payment(own).candidates.size shouldBe 1
                meera.payment(own).candidates.shouldBeEmpty()
                meera
                    .payment(own)
                    .transaction.suggestion
                    .shouldBeNull()
                meera.payment(own).actions shouldContainExactly listOf(TransactionAction.match, TransactionAction.private)
                meera.payments("scope=company&suggested=true").total shouldBe 0
                meera.payments("scope=company").suggested shouldBe 0
                karim.payments("").suggested shouldBe 1
                meera.act(own, TransactionAction.match, hidden.id).problem.errors shouldBe
                    listOf(FieldProblem("expenseId", FieldProblemCode.does_not_exist))

                // The payment is the company's, so finance sees that a receipt is there, and not in which draft it lies.
                val byCard = paid(card, aed("60.00"), merchant = "KARAK HOUSE")
                val receipt = spent(karim.id, aed("60.00"), merchant = "Karak House")
                claimed(receipt)
                karim
                    .payment(byCard)
                    .transaction.match
                    ?.expense
                    ?.claim
                    .shouldNotBeNull()
                val seen =
                    meera
                        .payment(byCard)
                        .transaction.match
                        .shouldNotBeNull()
                        .expense
                seen.id shouldBe receipt.id
                seen.claim.shouldBeNull()

                claimed(hidden, state = ClaimState.submitted)
                meera.payment(own).candidates.size shouldBe 1
            }
        }

        "one receipt goes to one payment, also when two people press at the same moment" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val card = card(karim.id)
                repeat(5) { round ->
                    val one = paid(card, aed("700.0$round"), merchant = "SOMEWHERE")
                    val two = paid(card, aed("800.0$round"), merchant = "SOMEWHERE ELSE")
                    val receipt = spent(karim.id, aed("750.00"), merchant = "Another Place $round")
                    val replies =
                        coroutineScope {
                            listOf(
                                async { karim.act(one, TransactionAction.match, receipt.id, version = 1) },
                                async { meera.act(two, TransactionAction.match, receipt.id, version = 1) },
                            ).awaitAll()
                        }
                    replies.map { it.status } shouldContainExactlyInAnyOrder listOf(200, 409)
                    replies.single { it.status == 409 }.problem.code shouldBe ProblemCode.already_matched
                }
            }
        }

        "a request that does not fit is told why" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val card = card(karim.id)
                val payment = paid(card, aed("184.00"))
                val other = spent(noura.id, aed("184.00"))
                karim.act(payment, TransactionAction.match).problem.errors shouldBe
                    listOf(FieldProblem("expenseId", FieldProblemCode.required))
                karim.act(payment, TransactionAction.refuse).problem.errors shouldBe
                    listOf(FieldProblem("expenseId", FieldProblemCode.required))
                karim.act(payment, TransactionAction.private, other.id).problem.errors shouldBe
                    listOf(FieldProblem("expenseId", FieldProblemCode.not_allowed))
                for (id in listOf(other.id, Uuid.random())) {
                    karim.act(payment, TransactionAction.match, id).problem.errors shouldBe
                        listOf(FieldProblem("expenseId", FieldProblemCode.does_not_exist))
                    karim.act(payment, TransactionAction.refuse, id).problem.code shouldBe ProblemCode.invalid
                }
                val stale = karim.act(payment, TransactionAction.private, version = 7).problem
                stale.code shouldBe ProblemCode.stale
                stale.details?.version shouldBe 1
                val wrong = karim.act(payment, TransactionAction.unmatch).problem
                wrong.code shouldBe ProblemCode.wrong_state
                wrong.details?.state shouldBe "open"
                karim.act(payment, TransactionAction.not_private).problem.code shouldBe ProblemCode.wrong_state
                karim.act(payment, TransactionAction.private, note = "x".repeat(301)).problem.errors shouldBe
                    listOf(FieldProblem("note", FieldProblemCode.too_long, 300))
                karim.act(Uuid.random(), TransactionAction.private, version = 1).problem.code shouldBe ProblemCode.not_found
            }
        }

        "the same request twice does one thing" {
            service(store) {
                val karim = visitor(Role.employee)
                val payment = paid(card(karim.id), aed("184.00"))
                val key = Uuid.random()
                val body = """{"action":"private","expenseId":null,"note":"","version":1}"""
                val first = karim.post("/cards/transactions/$payment/actions", body, key)
                val second = karim.post("/cards/transactions/$payment/actions", body, key)
                second.status shouldBe 200
                second.text shouldBe first.text
                karim.repayments().total shouldBe 1
            }
        }

        "a private payment is owed with its fee until it is paid back, let go or was not private after all" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val card = card(karim.id)
                val shoes = paid(card, usd("50.00"), merchant = "SHOE STORE", billed = aed("185.00"), fee = aed("3.70"))
                val gift = paid(card, aed("60.00"), merchant = "FLOWERS", on = "2026-12-21")
                val mistake = paid(card, aed("70.00"), merchant = "BOOKS", on = "2026-12-20")
                for (id in listOf(shoes, gift, mistake)) {
                    karim.act(id, TransactionAction.private, note = "My own").status shouldBe
                        200
                }

                val page = karim.repayments()
                page.items.map { it.transactionId } shouldContainExactly listOf(shoes, gift, mistake)
                page.items.map { it.amount } shouldContainExactly listOf(aed("188.70"), aed("60.00"), aed("70.00"))
                page.open shouldBe aed("318.70")

                val back = karim.act(mistake, TransactionAction.not_private).body<TransactionDetail>()
                back.transaction.state shouldBe TransactionState.open
                karim.repayments().total shouldBe 2

                val paidBack = meera.settle(page.items[0]).body<Repayment>()
                paidBack.state shouldBe RepaymentState.transferred
                paidBack.open shouldBe aed("0")
                paidBack.version shouldBe 2
                karim.payment(shoes).actions.shouldBeEmpty()
                val tooLate = karim.act(shoes, TransactionAction.not_private).problem
                tooLate.code shouldBe ProblemCode.wrong_state
                tooLate.details?.state shouldBe "transferred"
                meera.settle(paidBack).problem.code shouldBe ProblemCode.wrong_state

                meera.settle(page.items[1], SettleHow.waived, "  ").problem.errors shouldBe
                    listOf(FieldProblem("note", FieldProblemCode.required))
                meera.settle(page.items[1], SettleHow.waived, "A present for a client", version = 9).problem.code shouldBe
                    ProblemCode.stale
                meera.settle(page.items[1], SettleHow.waived, "A present for a client").body<Repayment>().note shouldBe
                    "A present for a client"
                karim.repayments("state=open").total shouldBe 0
                karim.repayments("state=waived").items.map { it.transactionId } shouldContainExactly listOf(gift)
                karim.repayments("state=transferred").total shouldBe 1
                karim.repayments().open shouldBe aed("0")
            }
        }

        "nobody lets the own debt go, and only finance settles" {
            service(store) {
                val meera = visitor(Role.finance)
                val karim = meera.colleague(Role.employee)
                val noura = meera.colleague(Role.manager)
                val hers = paid(card(meera.id), aed("60.00"))
                val his = paid(card(karim.id), aed("70.00"))
                meera.act(hers, TransactionAction.private)
                karim.act(his, TransactionAction.private)
                val all = meera.repayments()
                all.total shouldBe 2
                val own = all.items.single { it.person.id == meera.id }
                meera.settle(own, SettleHow.waived, "I like it").problem.code shouldBe ProblemCode.own_claim
                karim.settle(own).problem.code shouldBe ProblemCode.forbidden
                noura.settle(own).problem.code shouldBe ProblemCode.forbidden
                noura.repayments().total shouldBe 0
                karim.repayments().total shouldBe 1
                meera.colleague(Role.admin).settle(own).status shouldBe 200

                val stranger = visitor(Role.finance)
                stranger.settle(all.items.single { it.person.id == karim.id }).problem.code shouldBe ProblemCode.not_found
                nobody.settle(own).problem.code shouldBe ProblemCode.signed_out
            }
        }
    })
