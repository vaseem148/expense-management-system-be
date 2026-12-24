package masroof.service.claim

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import masroof.core.claim.ApprovalStep
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimButton
import masroof.core.claim.ClaimState
import masroof.core.claim.HistoryKind
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.core.rule.FindingCode
import masroof.service.Categories
import masroof.service.Reply
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.again
import masroof.service.api.ApprovalPage
import masroof.service.api.ApproveTogether
import masroof.service.api.ApprovedTogether
import masroof.service.api.Claim
import masroof.service.api.ClaimActionRequest
import masroof.service.api.ClaimSummary
import masroof.service.api.ClaimUpdate
import masroof.service.api.ClaimVersion
import masroof.service.api.FieldProblemCode
import masroof.service.api.Home
import masroof.service.api.NewClaim
import masroof.service.api.NewComment
import masroof.service.api.Page
import masroof.service.api.ProblemCode
import masroof.service.api.Tally
import masroof.service.claim
import masroof.service.collects
import masroof.service.does
import masroof.service.expense
import masroof.service.handsIn
import masroof.service.hasReceipt
import masroof.service.isFine
import masroof.service.large
import masroof.service.ride
import masroof.service.service
import masroof.service.shouldComplain
import masroof.service.spends
import masroof.service.unchanged
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

class ClaimTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "a claim collects expenses and shows what they come to" {
            service(store) {
                val karim = visitor(Role.employee)
                val taxi = karim.spends(ride(fils = 4_200, on = "2026-12-22"))
                val pens = karim.spends(ride(fils = 3_050, on = "2026-12-21", shop = "Al Noor", categoryId = Categories.office))
                val onCard = karim.spends(ride(fils = 1_000, on = "2026-12-23", shop = "Hala", paidWith = PaidWith.company_card))
                val claim = karim.collects(taxi, pens, onCard, title = "  Week 52 ")
                claim.title shouldBe "Week 52"
                claim.state shouldBe ClaimState.draft
                claim.number.shouldBeNull()
                claim.total shouldBe Money.aed(8_250)
                claim.payable shouldBe Money.aed(7_250)
                // In the order in which the money was spent.
                claim.expenses.map { it.id } shouldContainExactly listOf(pens.id, taxi.id, onCard.id)
                claim.history.map { it.kind } shouldContainExactly listOf(HistoryKind.created)
                claim.actions shouldContainExactlyInAnyOrder listOf(ClaimButton.edit, ClaimButton.delete, ClaimButton.submit)
                claim.waitingFor.shouldBeNull()
                claim.needsFinance shouldBe false
                karim.claim(claim.id) shouldBe claim
            }
        }

        "an expense is in one claim, and of the person who makes the claim" {
            service(store) {
                val karim = visitor(Role.employee)
                val taxi = karim.spends()
                val first = karim.collects(taxi)
                val refused = karim.post("/claims", NewClaim("Again", listOf(taxi.id))).problem
                refused.code shouldBe ProblemCode.already_claimed
                refused.details.shouldNotBeNull().expenseIds shouldBe listOf(taxi.id)

                val meera = karim.colleague(Role.finance)
                meera
                    .post(
                        "/claims",
                        NewClaim("Not mine", listOf(taxi.id)),
                    ).shouldComplain("expenseIds[0]", FieldProblemCode.does_not_exist)
                karim.post("/claims", NewClaim("   ", emptyList())).shouldComplain("title", FieldProblemCode.required)
                karim.list().total shouldBe 1

                // Out of the first, into a second.
                val empty =
                    karim
                        .put(
                            "/claims/${first.id}",
                            ClaimUpdate("Empty now", emptyList(), first.version),
                        ).isFine()
                        .body<Claim>()
                empty.expenses.shouldBeEmpty()
                empty.total shouldBe Money.aed(0)
                karim.expense(taxi.id).claim.shouldBeNull()
                karim
                    .collects(taxi)
                    .expenses
                    .single()
                    .id shouldBe taxi.id
            }
        }

        "changing a claim needs its version, and whatever changes in it gives it a new one" {
            service(store) {
                val karim = visitor(Role.employee)
                val taxi = karim.spends()
                val claim = karim.collects(taxi)
                karim.put("/expenses/${taxi.id}", karim.expense(taxi.id).unchanged().copy(merchant = "Uber")).isFine()
                val stale = karim.put("/claims/${claim.id}", ClaimUpdate("Other title", listOf(taxi.id), claim.version)).problem
                stale.code shouldBe ProblemCode.stale
                stale.details.shouldNotBeNull().version shouldBe claim.version + 1
                karim.delete("/claims/${claim.id}?version=${claim.version}").problem.code shouldBe ProblemCode.stale
            }
        }

        "a draft that nobody has seen can be deleted; its expenses stay" {
            service(store) {
                val karim = visitor(Role.employee)
                val taxi = karim.spends()
                val claim = karim.collects(taxi)
                karim.delete("/claims/${claim.id}?version=1").status shouldBe 204
                karim.get("/claims/${claim.id}").problem.code shouldBe ProblemCode.not_found
                karim.expense(taxi.id).claim.shouldBeNull()

                val handedIn = karim.handsIn(ride(shop = "Hala"))
                karim
                    .does(ClaimAction.withdraw, handedIn.id)
                    .isFine()
                    .body<Claim>()
                    .number shouldBe handedIn.number
                val back = karim.claim(handedIn.id)
                back.actions shouldContainExactlyInAnyOrder listOf(ClaimButton.edit, ClaimButton.submit)
                karim.delete("/claims/${back.id}?version=${back.version}").problem.code shouldBe ProblemCode.wrong_state
            }
        }

        "the way of a small claim: handed in, approved by the manager" {
            service(TestDatabase.create()) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn()
                claim.number shouldBe "C-2026-00001"
                claim.submittedAt shouldBe clock.now()
                claim.actions shouldContainExactly listOf(ClaimButton.withdraw)
                claim.waitingFor.shouldNotBeNull().let {
                    it.step shouldBe ApprovalStep.manager
                    it.person.shouldNotBeNull().id shouldBe noura.id
                }

                clock.advance(5.minutes)
                noura.claim(claim.id).actions shouldContainExactlyInAnyOrder
                    listOf(ClaimButton.approve, ClaimButton.request_changes, ClaimButton.reject)
                val approved = noura.does(ClaimAction.approve, claim.id).isFine().body<Claim>()
                approved.state shouldBe ClaimState.approved
                approved.decidedAt shouldBe clock.now()
                approved.actions.shouldBeEmpty()
                approved.history.map { it.kind } shouldContainExactly
                    listOf(HistoryKind.created, HistoryKind.submitted, HistoryKind.manager_approved)
                approved.history
                    .last()
                    .by
                    .shouldNotBeNull()
                    .id shouldBe noura.id
                // The next one gets the next number.
                karim.handsIn(ride(shop = "Hala")).number shouldBe "C-2026-00002"
            }
        }

        "a large claim goes on to finance, and nobody takes both steps" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val claim = karim.handsIn(large(karim))
                claim.needsFinance shouldBe true
                // It is not finance's turn yet.
                meera.does(ClaimAction.approve, claim.id).problem.code shouldBe ProblemCode.forbidden
                val halfWay = noura.does(ClaimAction.approve, claim.id).isFine().body<Claim>()
                halfWay.state shouldBe ClaimState.finance_review
                halfWay.decidedAt.shouldBeNull()
                noura.does(ClaimAction.approve, claim.id).problem.code shouldBe ProblemCode.forbidden
                val done = meera.does(ClaimAction.approve, claim.id).isFine().body<Claim>()
                done.state shouldBe ClaimState.approved
                done.history.map { it.kind } shouldContainExactly
                    listOf(HistoryKind.created, HistoryKind.submitted, HistoryKind.manager_approved, HistoryKind.finance_approved)
            }
        }

        "exactly five thousand dirhams are still the manager's, one fils more is not" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val five = karim.handsIn(large(karim, fils = 500_000))
                val more = karim.handsIn(large(karim, fils = 500_001, shop = "Emax"))
                noura
                    .does(ClaimAction.approve, five.id)
                    .isFine()
                    .body<Claim>()
                    .state shouldBe ClaimState.approved
                noura
                    .does(ClaimAction.approve, more.id)
                    .isFine()
                    .body<Claim>()
                    .state shouldBe ClaimState.finance_review
            }
        }

        "nobody decides about their own claim, whatever their role is" {
            service(store) {
                val noura = visitor(Role.manager)
                val meera = noura.colleague(Role.finance)
                val tomas = noura.colleague(Role.admin)

                // Nobody is above the manager here, so finance decides at once.
                val hers = noura.collects(noura.spends())
                val atFinance = noura.does(ClaimAction.submit, hers.id).isFine().body<Claim>()
                atFinance.state shouldBe ClaimState.finance_review
                atFinance.waitingFor.shouldNotBeNull().let {
                    it.step shouldBe ApprovalStep.finance
                    it.person.shouldBeNull()
                }
                noura.does(ClaimAction.approve, hers.id).problem.code shouldBe ProblemCode.own_claim
                noura.does(ClaimAction.reject, hers.id, "Not needed").problem.code shouldBe ProblemCode.own_claim
                tomas.does(ClaimAction.approve, hers.id).problem.code shouldBe ProblemCode.forbidden

                val meeras = meera.handsIn(large(meera))
                noura
                    .does(ClaimAction.approve, meeras.id)
                    .isFine()
                    .body<Claim>()
                    .state shouldBe ClaimState.finance_review
                meera.does(ClaimAction.approve, meeras.id).problem.code shouldBe ProblemCode.own_claim
                meera.approvals().items.map { it.claim.id } shouldContainExactly listOf(hers.id)
                meera.does(ClaimAction.approve, hers.id).isFine()
            }
        }

        "a claim goes back with a reason and comes again under its old number" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn()
                noura.does(ClaimAction.request_changes, claim.id, " x ").shouldComplain("reason", FieldProblemCode.too_short)
                noura.does(ClaimAction.reject, claim.id).shouldComplain("reason", FieldProblemCode.too_short)
                val back = noura.does(ClaimAction.request_changes, claim.id, "Who was in the taxi?").isFine().body<Claim>()
                back.state shouldBe ClaimState.changes_requested
                back.history.last().text shouldBe "Who was in the taxi?"
                val expense = karim.expense(claim.expenses.single().id)
                expense.editable shouldBe true
                karim.put("/expenses/${expense.id}", expense.unchanged().copy(attendees = "Priya and me")).isFine()

                clock.advance(1.days)
                val again =
                    karim
                        .again()
                        .does(ClaimAction.submit, claim.id)
                        .isFine()
                        .body<Claim>()
                again.number shouldBe claim.number
                again.submittedAt shouldBe clock.now()
            }
        }

        "a rejected claim is at its end" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn()
                noura
                    .does(ClaimAction.reject, claim.id, "This was a private ride")
                    .isFine()
                    .body<Claim>()
                    .state shouldBe
                    ClaimState.rejected
                for (action in listOf(ClaimAction.submit, ClaimAction.withdraw)) {
                    val refused = karim.does(action, claim.id).problem
                    refused.code shouldBe ProblemCode.wrong_state
                    refused.details.shouldNotBeNull().state shouldBe "rejected"
                }
                noura.does(ClaimAction.approve, claim.id).problem.code shouldBe ProblemCode.wrong_state
            }
        }

        "a rule that stops keeps the claim here, one that warns wants a sentence" {
            service(store) {
                val karim = visitor(Role.employee)
                karim.post("/claims", NewClaim("Nothing in it", emptyList())).isFine(201).body<Claim>().let {
                    karim.does(ClaimAction.submit, it.id).problem.code shouldBe ProblemCode.empty_claim
                }
                val fine = karim.spends(ride(shop = "Dubai Police", categoryId = Categories.fine))
                val old = karim.spends(ride(shop = "Old taxi", on = "2026-10-01"))
                val claim = karim.collects(fine, old, karim.spends())
                val stopped = karim.does(ClaimAction.submit, claim.id).problem
                stopped.code shouldBe ProblemCode.stopped_by_rules
                stopped.details.shouldNotBeNull().expenseIds shouldBe listOf(fine.id)

                karim.put("/expenses/${fine.id}", karim.expense(fine.id).unchanged().copy(categoryId = Categories.taxi)).isFine()
                val unexplained = karim.does(ClaimAction.submit, claim.id).problem
                unexplained.code shouldBe ProblemCode.justification_needed
                unexplained.details.shouldNotBeNull().expenseIds shouldBe listOf(old.id)

                val explained = karim.expense(old.id).unchanged().copy(justification = "I found the receipt only now")
                karim.put("/expenses/${old.id}", explained).isFine()
                karim
                    .does(ClaimAction.submit, claim.id)
                    .isFine()
                    .body<Claim>()
                    .findings.warn shouldBe 1
            }
        }

        "time goes on while a draft lies there: the rules are asked again when it is handed in" {
            service(store) {
                val karim = visitor(Role.employee)
                val claim = karim.collects(karim.spends(ride(on = "2026-12-01")))
                claim.findings.isClean shouldBe true
                clock.advance(60.days)
                val later = karim.again()
                val refused = later.does(ClaimAction.submit, claim.id).problem
                refused.code shouldBe ProblemCode.justification_needed
                // The refusal undid everything but the finding, or nobody could see what is in the way.
                later
                    .claim(claim.id)
                    .expenses
                    .single()
                    .findings
                    .map { it.code } shouldContainExactly listOf(FindingCode.too_old)
            }
        }

        "a claim does not grow too old on the table of the manager" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn(ride(on = "2026-11-10"))
                clock.advance(40.days)
                noura
                    .again()
                    .does(ClaimAction.approve, claim.id)
                    .isFine()
                    .body<Claim>()
                    .findings.isClean shouldBe true
            }
        }

        "what a colleague has handed in is recognised, but not told" {
            service(store) {
                val karim = visitor(Role.employee)
                val meera = karim.colleague(Role.finance)
                val noura = karim.colleague(Role.manager)
                val hers = meera.handsIn(ride(fils = 7_000, receiptId = meera.hasReceipt("one receipt")))
                clock.advance(1.hours)
                val his = karim.again().let { it.spends(ride(fils = 7_000, receiptId = it.hasReceipt("one receipt"))) }
                val finding = his.findings.single { it.code == FindingCode.duplicate_receipt }
                finding.details.other.shouldBeNull()
                val claim = karim.again().let { it.collects(it.expense(his.id)) }
                karim
                    .again()
                    .does(ClaimAction.submit, claim.id)
                    .problem.code shouldBe ProblemCode.stopped_by_rules
                noura
                    .again()
                    .claim(hers.id)
                    .findings.isClean shouldBe true
            }
        }

        "a claim without anything to pay back is closed by its approval" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn(ride(paidWith = PaidWith.company_card))
                val done = noura.does(ClaimAction.approve, claim.id).isFine().body<Claim>()
                done.state shouldBe ClaimState.closed
                done.history.map { it.kind }.takeLast(2) shouldContainExactly
                    listOf(HistoryKind.manager_approved, HistoryKind.closed)
            }
        }

        "somebody who read another version does not decide" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.handsIn()
                karim.does(ClaimAction.withdraw, claim.id).isFine()
                noura.act(ClaimAction.approve, claim).problem.let {
                    it.code shouldBe ProblemCode.wrong_state
                    it.details.shouldNotBeNull().state shouldBe "draft"
                }
                karim.does(ClaimAction.submit, claim.id).isFine()
                noura.act(ClaimAction.approve, claim).problem.code shouldBe ProblemCode.stale
                noura.does(ClaimAction.approve, claim.id).isFine()
            }
        }

        "everybody who sees a claim can say something about it, and nobody else" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val claim = karim.collects(karim.spends())
                noura.says(claim.id, "What is this?").problem.code shouldBe ProblemCode.not_found
                karim.does(ClaimAction.submit, claim.id).isFine()
                val talk = noura.says(claim.id, " Which client was it? ").isFine(201).body<Claim>()
                talk.history.last().let {
                    it.kind shouldBe HistoryKind.commented
                    it.text shouldBe "Which client was it?"
                    it.by.shouldNotBeNull().id shouldBe noura.id
                }
                // Talking changes nothing that somebody decides about.
                talk.version shouldBe karim.claim(claim.id).version
                noura.says(claim.id, "   ").shouldComplain("text", FieldProblemCode.required)
                visitor(Role.finance).says(claim.id, "Hello").problem.code shouldBe ProblemCode.not_found

                karim.does(ClaimAction.withdraw, claim.id).isFine()
                noura.says(claim.id, "And now?").problem.code shouldBe ProblemCode.not_found
                noura.get("/claims/${claim.id}").problem.code shouldBe ProblemCode.not_found
            }
        }

        "every filter of the list leaves something in and something out" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val draft = karim.collects(karim.spends(), title = "Still a draft")
                clock.advance(2.minutes)
                val waiting = karim.handsIn(ride(shop = "Hala"), title = "Trip to Riyadh")
                clock.advance(2.minutes)
                val hers = meera.handsIn(ride(shop = "Uber"), title = "Month end")

                karim.ids() shouldContainExactly listOf(waiting.id, draft.id)
                karim.ids("state=draft") shouldContainExactly listOf(draft.id)
                karim.ids("q=riyadh") shouldContainExactly listOf(waiting.id)
                noura.ids("scope=team") shouldContainExactly listOf(hers.id, waiting.id)
                noura.ids("scope=team&q=karim") shouldContainExactly listOf(waiting.id)
                noura.ids("scope=team&state=approved").shouldBeEmpty()
                meera.ids("scope=company&departmentId=${meera.person.departmentId}") shouldContainExactly listOf(hers.id)
                meera.ids("scope=company&from=2026-12-24&to=2026-12-24") shouldContainExactly listOf(hers.id, waiting.id)
                meera.ids("scope=company&from=2026-12-25").shouldBeEmpty()
                meera.ids("scope=company&to=2026-12-23").shouldBeEmpty()
                noura.list("scope=team&limit=1&page=2").let {
                    it.total shouldBe 2
                    it.items.single().id shouldBe waiting.id
                }
                karim.get("/claims?scope=team").problem.code shouldBe ProblemCode.forbidden
                noura.get("/claims?scope=company").problem.code shouldBe ProblemCode.forbidden
            }
        }

        "the inbox holds what one can decide, the oldest first, and says what is clean" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val meera = karim.colleague(Role.finance)
                val clean = karim.handsIn(ride(fils = 4_000))
                clock.advance(1.minutes)
                val late = ride(shop = "Old taxi", on = "2026-10-01", justification = "Found it only now")
                val warned = karim.handsIn(late, ride(shop = "Hala", categoryId = Categories.office))
                clock.advance(1.minutes)
                val big = karim.handsIn(large(karim))
                noura.does(ClaimAction.approve, big.id).isFine()

                val inbox = noura.approvals()
                inbox.items.map { it.claim.id } shouldContainExactly listOf(clean.id, warned.id)
                inbox.items.map { it.clean } shouldContainExactly listOf(true, false)
                inbox.items[1].notable.map { it.code } shouldContainExactly listOf(FindingCode.too_old)
                inbox.items[1].categories shouldContainExactly listOf(Categories.taxi, Categories.office)
                inbox.clean shouldBe Tally(1, Money.aed(4_000))
                noura.approvals("clean=true").items.map { it.claim.id } shouldContainExactly listOf(clean.id)
                noura.approvals("clean=false").let {
                    it.items.map { item -> item.claim.id } shouldContainExactly listOf(warned.id)
                    it.clean shouldBe Tally(1, Money.aed(4_000))
                }

                val atFinance = meera.approvals().items.single()
                atFinance.claim.id shouldBe big.id
                atFinance.step shouldBe ApprovalStep.finance
                atFinance.managerBy.shouldNotBeNull().id shouldBe noura.id
                karim.get("/approvals").problem.code shouldBe ProblemCode.forbidden

                // The inbox, the buttons and the number on the start page mean the same.
                for (decider in listOf(noura, meera)) {
                    val waiting = decider.approvals()
                    waiting.items.forEach { (ClaimButton.approve in decider.claim(it.claim.id).actions) shouldBe true }
                    val numbers =
                        decider
                            .get("/home")
                            .isFine()
                            .body<Home>()
                            .approvals
                            .shouldNotBeNull()
                    numbers.waiting.count shouldBe waiting.total
                    numbers.clean shouldBe waiting.clean
                    numbers.oldest shouldBe
                        waiting.items
                            .first()
                            .claim.submittedAt
                }
                noura.claim(big.id).actions.shouldBeEmpty()
            }
        }

        "several clean claims are approved together, and each says what happened" {
            service(store) {
                val karim = visitor(Role.employee)
                val noura = karim.colleague(Role.manager)
                val good = karim.handsIn()
                val changed = karim.handsIn(ride(shop = "Hala"))
                val gone = karim.handsIn(ride(shop = "Uber"))
                karim.does(ClaimAction.withdraw, gone.id).isFine()
                val warned = karim.handsIn(ride(shop = "Old taxi", on = "2026-10-01", justification = "Found it only now"))
                val wanted =
                    ApproveTogether(
                        listOf(
                            ClaimVersion(gone.id, gone.version),
                            ClaimVersion(good.id, good.version),
                            ClaimVersion(changed.id, changed.version - 1),
                            ClaimVersion(warned.id, warned.version),
                        ),
                    )
                val results =
                    noura
                        .post("/approvals", wanted)
                        .isFine()
                        .body<ApprovedTogether>()
                        .results
                results.map { it.id } shouldContainExactly wanted.claims.map { it.id }
                results.map { it.problem } shouldContainExactly
                    listOf(ProblemCode.wrong_state, null, ProblemCode.stale, ProblemCode.stopped_by_rules)
                results.map { it.state } shouldContainExactly
                    listOf(ClaimState.draft, ClaimState.approved, ClaimState.submitted, ClaimState.submitted)
                karim.claim(good.id).state shouldBe ClaimState.approved

                val stranger = visitor(Role.manager)
                stranger
                    .post("/approvals", ApproveTogether(listOf(ClaimVersion(changed.id, 1))))
                    .shouldComplain("claims[0].id", FieldProblemCode.does_not_exist)
            }
        }
    })

private suspend fun Visitor.act(
    action: ClaimAction,
    seen: Claim,
): Reply = post("/claims/${seen.id}/actions", ClaimActionRequest(action, "", seen.version))

private suspend fun Visitor.says(
    claimId: Uuid,
    text: String,
): Reply = post("/claims/$claimId/comments", NewComment(text))

private suspend fun Visitor.approvals(query: String = ""): ApprovalPage = get("/approvals?$query").isFine().body()

private suspend fun Visitor.list(query: String = ""): Page<ClaimSummary> = get("/claims?$query").isFine().body()

private suspend fun Visitor.ids(query: String = ""): List<Uuid> = list(query).items.map { it.id }
