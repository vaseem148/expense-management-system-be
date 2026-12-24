package masroof.core.claim

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import masroof.core.claim.ClaimAction.approve
import masroof.core.claim.ClaimAction.reject
import masroof.core.claim.ClaimAction.request_changes
import masroof.core.claim.ClaimAction.submit
import masroof.core.claim.ClaimAction.withdraw
import masroof.core.claim.ClaimState.approved
import masroof.core.claim.ClaimState.changes_requested
import masroof.core.claim.ClaimState.closed
import masroof.core.claim.ClaimState.draft
import masroof.core.claim.ClaimState.finance_review
import masroof.core.claim.ClaimState.in_payment
import masroof.core.claim.ClaimState.paid
import masroof.core.claim.ClaimState.rejected
import masroof.core.claim.ClaimState.submitted
import masroof.core.expense.Role
import masroof.core.id
import masroof.core.money.Money.Companion.aed
import masroof.core.rule.Finding
import masroof.core.rule.FindingCode
import masroof.core.rule.FindingDetails
import masroof.core.rule.Severity

class ClaimFlowTest :
    StringSpec({
        val flow = ClaimFlow(financeAbove = aed(500_000))
        val owner = Actor(id(1), Role.employee)
        val manager = Actor(id(2), Role.manager)
        val finance = Actor(id(3), Role.finance)
        val otherManager = Actor(id(4), Role.manager)
        val admin = Actor(id(5), Role.admin)
        val everybody = listOf(owner, manager, finance, otherManager, admin)

        fun checked(
            number: Int,
            severity: Severity? = null,
            justification: String = "",
        ) = CheckedExpense(
            id(number),
            listOfNotNull(severity?.let { Finding(FindingCode.over_limit, it, FindingDetails()) }),
            justification,
        )

        fun claim(
            state: ClaimState,
            total: Long = 100_000,
            payable: Long = total,
            managed: Boolean = true,
            expenses: List<CheckedExpense> = listOf(checked(10)),
        ) = ClaimFacts(
            state = state,
            ownerId = owner.id,
            managerId = manager.id.takeIf { managed },
            total = aed(total),
            payable = aed(payable),
            expenses = expenses,
            managerStepBy = manager.id.takeIf { state == finance_review && managed },
            wasSubmitted = state != draft,
        )

        "the whole table: what is not in it is refused, for everybody, in every state" {
            val possible =
                mapOf(
                    Triple(draft, submit, owner) to submitted,
                    Triple(changes_requested, submit, owner) to submitted,
                    Triple(submitted, withdraw, owner) to draft,
                    Triple(finance_review, withdraw, owner) to draft,
                    Triple(submitted, approve, manager) to approved,
                    Triple(submitted, request_changes, manager) to changes_requested,
                    Triple(submitted, reject, manager) to rejected,
                    Triple(finance_review, approve, finance) to approved,
                    Triple(finance_review, request_changes, finance) to changes_requested,
                    Triple(finance_review, reject, finance) to rejected,
                )
            for (state in ClaimState.entries) {
                for (action in ClaimAction.entries) {
                    for (person in everybody) {
                        withClue("$state, $action, ${person.role}") {
                            val outcome = flow.act(claim(state), action, person)
                            when (val to = possible[Triple(state, action, person)]) {
                                null -> outcome.shouldBeInstanceOf<Outcome.Refused>()
                                else -> outcome.shouldBeInstanceOf<Outcome.Moved>().state shouldBe to
                            }
                        }
                    }
                }
            }
        }

        "the buttons are exactly what is not refused" {
            for (state in ClaimState.entries) {
                for (person in everybody) {
                    withClue("$state, ${person.role}") {
                        val facts = claim(state)
                        val possible =
                            ClaimAction.entries
                                .filter {
                                    flow.act(
                                        facts,
                                        it,
                                        person,
                                    ) is Outcome.Moved
                                }.map { ClaimButton.valueOf(it.name) }
                        val buttons = flow.buttons(facts, person)
                        (buttons - ClaimButton.edit - ClaimButton.delete) shouldBe possible.toSet()
                        (ClaimButton.edit in buttons) shouldBe (person == owner && (state == draft || state == changes_requested))
                        (ClaimButton.delete in buttons) shouldBe (person == owner && state == draft)
                    }
                }
            }
        }

        "a claim that was handed in once keeps its number and cannot be deleted" {
            (ClaimButton.delete in flow.buttons(claim(draft).copy(wasSubmitted = true), owner)) shouldBe false
        }

        "nobody decides about the own claim, whatever the role" {
            for (role in Role.entries) {
                val boss = Actor(owner.id, role)
                for (state in listOf(submitted, finance_review)) {
                    for (action in listOf(approve, request_changes, reject)) {
                        flow.act(claim(state), action, boss) shouldBe Outcome.Refused(Refusal.own_claim)
                        // also when somebody has made them their own manager
                        flow.act(claim(state).copy(managerId = owner.id), action, boss) shouldBe
                            Outcome.Refused(Refusal.own_claim)
                    }
                }
                flow.buttons(claim(finance_review), boss) shouldBe setOf(ClaimButton.withdraw)
            }
        }

        "above the threshold finance comes after the manager, at the threshold it does not" {
            flow.act(claim(submitted, total = 500_000), approve, manager) shouldBe
                Outcome.Moved(approved, listOf(HistoryKind.manager_approved), ApprovalStep.manager)
            flow.act(claim(submitted, total = 500_001), approve, manager) shouldBe
                Outcome.Moved(finance_review, listOf(HistoryKind.manager_approved), ApprovalStep.manager)
            flow.act(claim(finance_review, total = 500_001), approve, finance) shouldBe
                Outcome.Moved(approved, listOf(HistoryKind.finance_approved), ApprovalStep.finance)
        }

        "nobody takes both steps, also when the manager works in finance" {
            val head = Actor(manager.id, Role.finance)
            flow.act(claim(finance_review, total = 600_000), approve, head) shouldBe Outcome.Refused(Refusal.forbidden)
            flow.buttons(claim(finance_review, total = 600_000), head) shouldBe emptySet()
            flow.act(claim(finance_review, total = 600_000), approve, finance).shouldBeInstanceOf<Outcome.Moved>()
        }

        "the managing partner has no manager: straight to finance" {
            val handedIn = flow.act(claim(draft, managed = false), submit, owner)
            handedIn shouldBe Outcome.Moved(finance_review, listOf(HistoryKind.submitted), newRound = true)
            flow.needsFinance(claim(draft, managed = false)) shouldBe true
            flow.act(claim(finance_review, managed = false), approve, finance) shouldBe
                Outcome.Moved(approved, listOf(HistoryKind.finance_approved), ApprovalStep.finance)
        }

        "a claim whose manager is gone while it waits is taken by finance" {
            val orphan = claim(submitted, managed = false)
            flow.waitingFor(orphan) shouldBe ApprovalStep.finance
            flow.act(orphan, approve, finance).shouldBeInstanceOf<Outcome.Moved>().state shouldBe approved
        }

        "all of it on a company card: approved and closed, there is nothing to pay" {
            flow.act(claim(submitted, payable = 0), approve, manager) shouldBe
                Outcome.Moved(closed, listOf(HistoryKind.manager_approved, HistoryKind.closed), ApprovalStep.manager)
            flow.act(claim(submitted, payable = 1), approve, manager).shouldBeInstanceOf<Outcome.Moved>().state shouldBe approved
            flow
                .act(
                    claim(submitted, total = 600_000, payable = 0),
                    approve,
                    manager,
                ).shouldBeInstanceOf<Outcome.Moved>()
                .state shouldBe
                finance_review
            flow.act(claim(finance_review, total = 600_000, payable = 0), approve, finance) shouldBe
                Outcome.Moved(closed, listOf(HistoryKind.finance_approved, HistoryKind.closed), ApprovalStep.finance)
        }

        "handing in: something is in it, nothing stops, every warning has a sentence" {
            flow.act(claim(draft, expenses = emptyList()), submit, owner) shouldBe Outcome.Refused(Refusal.empty_claim)
            flow.act(
                claim(draft, expenses = listOf(checked(10), checked(11, Severity.stop, "because"), checked(12, Severity.warn))),
                submit,
                owner,
            ) shouldBe Outcome.Refused(Refusal.stopped_by_rules, listOf(id(11)))
            flow.act(claim(draft, expenses = listOf(checked(10), checked(12, Severity.warn, "  "))), submit, owner) shouldBe
                Outcome.Refused(Refusal.justification_needed, listOf(id(12)))
            flow
                .act(
                    claim(draft, expenses = listOf(checked(12, Severity.warn, "The only room"), checked(13, Severity.inform))),
                    submit,
                    owner,
                ).shouldBeInstanceOf<Outcome.Moved>()
        }

        "what stops now stops the approval too, a warning does not" {
            flow.act(claim(submitted, expenses = listOf(checked(11, Severity.stop))), approve, manager) shouldBe
                Outcome.Refused(Refusal.stopped_by_rules, listOf(id(11)))
            flow
                .act(
                    claim(submitted, expenses = listOf(checked(11, Severity.warn))),
                    approve,
                    manager,
                ).shouldBeInstanceOf<Outcome.Moved>()
            // sending it back is always possible
            flow
                .act(claim(submitted, expenses = listOf(checked(11, Severity.stop))), request_changes, manager)
                .shouldBeInstanceOf<Outcome.Moved>()
        }

        "every state has a way out, or is an end" {
            val ends = setOf(paid, closed, rejected)
            for (state in ClaimState.entries - ends) {
                val byPeople =
                    everybody.any { person ->
                        ClaimAction.entries.any { flow.act(claim(state), it, person) is Outcome.Moved }
                    }
                val byPayment = PaymentStep.entries.any { flow.pay(state, owner.id, it, finance.id) is Outcome.Moved }
                withClue(state) { (byPeople || byPayment) shouldBe true }
            }
            for (state in ends) {
                everybody.all { person -> flow.buttons(claim(state), person).isEmpty() } shouldBe true
                PaymentStep.entries.all { flow.pay(state, owner.id, it, finance.id) is Outcome.Refused } shouldBe true
            }
        }

        "a batch takes approved claims, pays them or gives them back" {
            flow.pay(approved, owner.id, PaymentStep.put_into_batch, finance.id) shouldBe
                Outcome.Moved(in_payment, listOf(HistoryKind.in_payment))
            flow.pay(in_payment, owner.id, PaymentStep.batch_paid, finance.id) shouldBe
                Outcome.Moved(paid, listOf(HistoryKind.paid))
            flow.pay(in_payment, owner.id, PaymentStep.batch_cancelled, finance.id) shouldBe
                Outcome.Moved(approved, listOf(HistoryKind.payment_cancelled))
            flow.pay(in_payment, owner.id, PaymentStep.put_into_batch, finance.id) shouldBe Outcome.Refused(Refusal.wrong_state)
            flow.pay(approved, finance.id, PaymentStep.put_into_batch, finance.id) shouldBe Outcome.Refused(Refusal.own_claim)
        }
    })
