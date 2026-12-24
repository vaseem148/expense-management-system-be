package masroof.service.card

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import masroof.core.claim.ClaimState
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.match.MatchReasonCode
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.ActivityKind
import masroof.service.api.MatchHow
import masroof.service.api.ProblemCode
import masroof.service.api.TransactionAction
import masroof.service.api.TransactionActionRequest
import masroof.service.api.TransactionDetail
import masroof.service.api.TransactionState
import masroof.service.card
import masroof.service.changed
import masroof.service.claimed
import masroof.service.db.ActivityTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.MatchCandidateTable
import masroof.service.db.RefusedPairTable
import masroof.service.deleted
import masroof.service.emptyWorlds
import masroof.service.expense
import masroof.service.paid
import masroof.service.service
import masroof.service.signedIn
import masroof.service.spent
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

suspend fun Visitor.payment(id: Uuid): TransactionDetail = get("/cards/transactions/$id").body()

suspend fun Visitor.act(
    id: Uuid,
    action: TransactionAction,
    expenseId: Uuid? = null,
    note: String = "",
    version: Int? = null,
) = post(
    "/cards/transactions/$id/actions",
    TransactionActionRequest(
        action,
        expenseId,
        note,
        version ?: payment(id).transaction.version,
    ),
)

class CardMatchingTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "a payment and its receipt find each other, whichever comes first" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val card = card(karim.id)
                val lunch = paid(card, aed("184.00"))
                karim.payment(lunch).transaction.state shouldBe TransactionState.open
                val receipt = spent(karim.id, aed("184.00"))
                val taxi = spent(karim.id, aed("42.50"), merchant = "Hala Taxi", on = "2026-12-23")
                val ride = paid(card, aed("42.50"), merchant = "HALA TAXI DUBAI AE", on = "2026-12-23")

                val first = karim.payment(lunch).transaction
                first.state shouldBe TransactionState.matched
                first.match
                    .shouldNotBeNull()
                    .expense.id shouldBe receipt.id
                first.match.how shouldBe MatchHow.by_itself
                first.suggestion.shouldBeNull()
                karim
                    .payment(ride)
                    .transaction.match
                    ?.expense
                    ?.id shouldBe taxi.id
                expense(taxi.id).transactionId shouldBe ride
                happened(lunch) shouldContainExactly listOf(ActivityKind.card_paid, ActivityKind.card_matched)
            }
        }

        "own money is only suggested, and a person makes the company's card of it" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val payment = paid(card(karim.id), aed("184.00"))
                val receipt = spent(karim.id, aed("184.00"), paidWith = PaidWith.own_money, inCash = true)
                val claimId = claimed(receipt)

                val open = karim.payment(payment)
                open.transaction.state shouldBe TransactionState.open
                open.transaction.suggestion
                    .shouldNotBeNull()
                    .expense.id shouldBe receipt.id
                open.actions shouldContainExactly
                    listOf(TransactionAction.match, TransactionAction.refuse, TransactionAction.private)

                val matched = karim.act(payment, TransactionAction.match, receipt.id).body<TransactionDetail>()
                matched.transaction.match
                    .shouldNotBeNull()
                    .how shouldBe MatchHow.by_person
                matched.transaction.version shouldBe 2
                matched.actions shouldContainExactly listOf(TransactionAction.unmatch)
                val after = expense(receipt.id)
                after.paidWith shouldBe PaidWith.company_card
                after.paidInCash shouldBe false
                after.version shouldBe receipt.version + 1
                after.claim?.id shouldBe claimId
            }
        }

        "what somebody approves at this moment does not become another expense" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val payment = paid(card(karim.id), aed("184.00"))
                val own = spent(karim.id, aed("184.00"), paidWith = PaidWith.own_money)
                claimed(own, state = ClaimState.submitted)
                val refused = karim.act(payment, TransactionAction.match, own.id).problem
                refused.code shouldBe ProblemCode.wrong_state
                refused.details?.state shouldBe "submitted"

                val byCard = spent(karim.id, aed("90.00"), merchant = "Cloud Nest", paidWith = PaidWith.company_card)
                claimed(byCard, state = ClaimState.approved)
                val other = paid(card(karim.id), aed("99.00"), merchant = "SOMETHING ELSE")
                karim.act(other, TransactionAction.match, byCard.id).status shouldBe 200
            }
        }

        "a pair that was taken apart never comes back by itself, only by hand" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val payment = paid(card(karim.id), aed("184.00"))
                val receipt = spent(karim.id, aed("184.00"))
                val open = karim.act(payment, TransactionAction.unmatch, note = "Wrong table").body<TransactionDetail>()
                open.transaction.state shouldBe TransactionState.open
                open.transaction.note shouldBe "Wrong table"
                open.transaction.suggestion.shouldBeNull()
                open.candidates.shouldBeEmpty()
                open.transaction.version shouldBe 3
                expense(receipt.id).paidWith shouldBe PaidWith.company_card

                clock.advance(5.minutes)
                changed(expense(receipt.id)) { it.copy(purpose = "Lunch with the client of Al Ain") }
                spent(karim.id, aed("12.00"), merchant = "Karak House")
                karim.payment(payment).candidates.shouldBeEmpty()

                karim.act(payment, TransactionAction.match, receipt.id).status shouldBe 200
                store.read { RefusedPairTable.selectAll().count() } shouldBe 0
                // Two of the program (paid, matched) and two of Karim.
                happened(payment) shouldContainExactly
                    listOf(
                        ActivityKind.card_paid,
                        ActivityKind.card_matched,
                        ActivityKind.card_unmatched,
                        ActivityKind.card_matched,
                    )
            }
        }

        "\"not this one\" brings the next candidate forward" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val payment = paid(card(karim.id), aed("184.00"))
                val one = spent(karim.id, aed("184.00"), paidWith = PaidWith.own_money)
                val two = spent(karim.id, aed("184.00"), paidWith = PaidWith.own_money, on = "2026-12-21")
                karim
                    .payment(payment)
                    .transaction.suggestion
                    ?.expense
                    ?.id shouldBe one.id
                val next = karim.act(payment, TransactionAction.refuse, one.id).body<TransactionDetail>()
                next.transaction.suggestion
                    ?.expense
                    ?.id shouldBe two.id
                next.candidates.map { it.expense.id } shouldContainExactly listOf(two.id)
                karim
                    .act(payment, TransactionAction.refuse, two.id)
                    .body<TransactionDetail>()
                    .candidates
                    .shouldBeEmpty()
            }
        }

        "two that look the same are not decided by the program" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val card = card(karim.id)
                spent(karim.id, aed("25.00"), merchant = "Karak House")
                spent(karim.id, aed("25.00"), merchant = "Karak House")
                val payment = paid(card, aed("25.00"), merchant = "KARAK HOUSE LLC")
                val shown = karim.payment(payment)
                shown.transaction.state shouldBe TransactionState.open
                shown.candidates.size shouldBe 2
                val reasons =
                    shown.transaction.suggestion
                        .shouldNotBeNull()
                        .reasons
                reasons.map { it.code }.contains(MatchReasonCode.another_candidate) shouldBe true
            }
        }

        "a receipt that changes is looked at again: what the program did may come apart, what a person did stays" {
            service(store, replacements = emptyWorlds) {
                val karim = visitor(Role.employee)
                val card = card(karim.id)
                val lunch = paid(card, aed("184.00"))
                val receipt = spent(karim.id, aed("184.00"))
                clock.advance(1.minutes)
                changed(receipt) { it.copy(purpose = "Another purpose") }
                karim.payment(lunch).transaction.state shouldBe TransactionState.matched
                karim.payment(lunch).transaction.version shouldBe 2

                clock.advance(1.minutes)
                changed(expense(receipt.id)) { it.copy(amount = aed("284.00")) }
                karim.payment(lunch).transaction.state shouldBe TransactionState.open

                karim.act(lunch, TransactionAction.match, receipt.id).status shouldBe 200
                clock.advance(1.minutes)
                changed(expense(receipt.id)) { it.copy(amount = aed("999.00")) }
                val kept = karim.payment(lunch).transaction
                kept.state shouldBe TransactionState.matched
                kept.match
                    .shouldNotBeNull()
                    .reasons
                    .first()
                    .difference shouldBe aed("815.00")

                clock.advance(1.minutes)
                changed(expense(receipt.id)) { it.copy(paidWith = PaidWith.own_money) }
                karim.payment(lunch).transaction.state shouldBe TransactionState.open

                changed(expense(receipt.id)) { it.copy(paidWith = PaidWith.company_card, amount = aed("184.00")) }
                karim.payment(lunch).transaction.state shouldBe TransactionState.matched
                deleted(expense(receipt.id))
                karim.payment(lunch).transaction.state shouldBe TransactionState.open
            }
        }

        "whatever happens in whatever order, every payment has one receipt at most and no refused pair comes back" {
            service(store, replacements = emptyWorlds) {
                for (seed in 1..6) {
                    val dice = Random(seed)
                    val karim = visitor(Role.employee)
                    val card = card(karim.id)
                    val shops =
                        listOf(
                            "Karak House" to "KARAK HOUSE LLC",
                            "Hala Taxi" to "HALA TAXI DUBAI",
                            "Cloud Nest" to "CLOUDNEST.IO",
                        )
                    val payments = mutableListOf<Uuid>()
                    val expenses = mutableListOf<Uuid>()
                    repeat(40) { step ->
                        clock.advance(1.minutes)
                        val (shop, bank) = shops.random(dice)
                        val amount = aed("${dice.nextInt(20, 24)}.00")
                        val day = "2026-12-${dice.nextInt(18, 24)}"
                        when (dice.nextInt(9)) {
                            0, 1 -> {
                                payments += paid(card, amount, bank, day)
                            }

                            2, 3 -> {
                                val with = if (dice.nextInt(4) == 0) PaidWith.own_money else PaidWith.company_card
                                expenses += spent(karim.id, amount, shop, day, with).id
                            }

                            4 -> {
                                expenses.randomOrNull(dice)?.let { id -> changed(expense(id)) { it.copy(amount = amount) } }
                            }

                            5 -> {
                                expenses.randomOrNull(dice)?.let {
                                    deleted(expense(it))
                                    expenses -= it
                                }
                            }

                            else -> {
                                payments.randomOrNull(dice)?.let { id ->
                                    // Minutes pass, and with them the access token.
                                    val his = signedIn(karim.id)
                                    val shown = his.payment(id)
                                    val action = shown.actions.random(dice)
                                    val named = action == TransactionAction.match || action == TransactionAction.refuse
                                    val expenseId =
                                        if (named) {
                                            shown.candidates
                                                .randomOrNull(
                                                    dice,
                                                )?.expense
                                                ?.id ?: return@let
                                        } else {
                                            null
                                        }
                                    his.act(id, action, expenseId).status shouldBe 200
                                }
                            }
                        }
                        inOrder("seed $seed, step $step")
                    }
                }
            }
        }
    })

/** What the bank and the program and people did with a payment, the oldest first. */
suspend fun ServiceScope.happened(payment: Uuid): List<ActivityKind> =
    store.read {
        ActivityTable
            .selectAll()
            .where { ActivityTable.linkId eq payment.toString() }
            .orderBy(ActivityTable.id)
            .map { it[ActivityTable.kind] }
    }

/** What has to be true at any moment, for all payments in the database. */
private suspend fun ServiceScope.inOrder(clue: String) =
    store.read {
        io.kotest.assertions.withClue(clue) {
            val payments = CardTransactionTable.selectAll().associateBy { it[CardTransactionTable.id] }
            val refused =
                RefusedPairTable
                    .selectAll()
                    .map { it[RefusedPairTable.transactionId] to it[RefusedPairTable.expenseId] }
                    .toSet()
            val pairs =
                payments.values.mapNotNull { row ->
                    row[CardTransactionTable.expenseId]?.let {
                        row[CardTransactionTable.id] to
                            it
                    }
                }
            pairs.map { it.second }.distinct().size shouldBe pairs.size
            pairs.filter { it in refused }.shouldBeEmpty()
            for (candidate in MatchCandidateTable.selectAll()) {
                val payment = payments.getValue(candidate[MatchCandidateTable.transactionId])
                payment[CardTransactionTable.state] shouldBe TransactionState.open
                val pair = candidate[MatchCandidateTable.transactionId] to candidate[MatchCandidateTable.expenseId]
                (pair in refused) shouldBe false
                pairs.none { it.second == pair.second } shouldBe true
            }
            val suggestions =
                MatchCandidateTable
                    .selectAll()
                    .where {
                        MatchCandidateTable.rank eq SUGGESTION
                    }.map { it[MatchCandidateTable.expenseId] }
            suggestions.distinct().size shouldBe suggestions.size
        }
    }
