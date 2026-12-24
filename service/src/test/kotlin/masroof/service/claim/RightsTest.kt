package masroof.service.claim

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimAction
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.service.Reply
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.api.ApproveTogether
import masroof.service.api.ApprovedTogether
import masroof.service.api.ClaimActionRequest
import masroof.service.api.ClaimSummary
import masroof.service.api.ClaimUpdate
import masroof.service.api.ClaimVersion
import masroof.service.api.ExpenseSummary
import masroof.service.api.FieldProblemCode
import masroof.service.api.NewClaim
import masroof.service.api.NewComment
import masroof.service.api.NewPayment
import masroof.service.api.Page
import masroof.service.api.PasswordChange
import masroof.service.api.Payment
import masroof.service.api.PaymentAction
import masroof.service.api.PaymentActionRequest
import masroof.service.api.PaymentSummary
import masroof.service.api.ProblemCode
import masroof.service.asChange
import masroof.service.claim
import masroof.service.contract.Access
import masroof.service.contract.Contract
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.DepartmentTable
import masroof.service.db.PersonTable
import masroof.service.does
import masroof.service.handsIn
import masroof.service.isFine
import masroof.service.ride
import masroof.service.service
import masroof.service.shouldComplain
import masroof.service.signedInAs
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** One of each: what somebody could try to open or to change. */
private class Things(
    val expense: Uuid = Uuid.generateV7(),
    val claim: Uuid = Uuid.generateV7(),
    val payment: Uuid = Uuid.generateV7(),
)

private class Call(
    val operation: String,
    val send: suspend Visitor.(Things) -> Reply,
)

private val reading =
    listOf(
        Call("getExpense") { get("/expenses/${it.expense}") },
        Call("getClaim") { get("/claims/${it.claim}") },
        Call("getPayment") { get("/payments/${it.payment}") },
        Call("getPaymentCsv") { get("/payments/${it.payment}/csv") },
    )

private val changing =
    listOf(
        Call("updateExpense") { put("/expenses/${it.expense}", ride().asChange(1)) },
        Call("deleteExpense") { delete("/expenses/${it.expense}?version=1") },
        Call("updateClaim") { put("/claims/${it.claim}", ClaimUpdate("Mine now", emptyList(), 1)) },
        Call("deleteClaim") { delete("/claims/${it.claim}?version=1") },
        Call("actOnClaim") { post("/claims/${it.claim}/actions", ClaimActionRequest(ClaimAction.approve, "", 1)) },
        Call("commentOnClaim") { post("/claims/${it.claim}/comments", NewComment("What was this?")) },
        Call("actOnPayment") {
            post("/payments/${it.payment}/actions", PaymentActionRequest(PaymentAction.paid, LocalDate(2026, 12, 24), "", 1))
        },
    )

/** Those that name nothing in their address. */
private val general =
    listOf(
        Call("changePassword") { put("/me/password", PasswordChange("whatever it was", "another long password")) },
        Call("getHome") { get("/home") },
        Call("listExpenses") { get("/expenses") },
        Call("createExpense") { post("/expenses", ride()) },
        Call("checkExpense") { post("/expenses/check", ride()) },
        Call("listClaims") { get("/claims") },
        Call("createClaim") { post("/claims", NewClaim("Client visits", emptyList())) },
        Call("listApprovals") { get("/approvals") },
        Call("approveTogether") { post("/approvals", ApproveTogether(listOf(ClaimVersion(it.claim, 1)))) },
        Call("listPayable") { get("/payments/ready") },
        Call("listPayments") { get("/payments") },
        Call("createPayment") { post("/payments", NewPayment(listOf(it.claim))) },
    )

/** Who may do what on the way of the money: every operation for every role, and what belongs to somebody else. */
class RightsTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        val everything = reading + changing + general
        val access = Contract.load().operations.associate { it.id to it.access }

        "this test knows every operation on the way of the money" {
            val ofOthers = setOf("decideVat")
            Contract
                .load()
                .operations
                .filter { it.path.split("/")[1] in setOf("expenses", "claims", "approvals", "payments", "home") }
                .map { it.id }
                .filter { id -> id !in ofOthers && everything.none { it.operation == id } }
                .shouldBeEmpty()
        }

        "without a session there is nothing" {
            service(store) {
                everything.forEach { call ->
                    withClue(call.operation) { call.send(nobody, Things()).problem.code shouldBe ProblemCode.signed_out }
                }
            }
        }

        "every role may do exactly what the contract says" {
            service(store) {
                val karim = visitor(Role.employee)
                for (role in Role.entries) {
                    val somebody = karim.colleague(role)
                    for (call in everything) {
                        val reply = call.send(somebody, Things())
                        val isAllowed = role in (access.getValue(call.operation) as Access.SignedIn).roles
                        val isForbidden = reply.status == 403 && reply.problem.code == ProblemCode.forbidden
                        withClue("${call.operation} as $role: ${reply.status} ${reply.text.take(200)}") {
                            isForbidden shouldBe
                                !isAllowed
                        }
                    }
                }
            }
        }

        "the things of another visitor are not there" {
            service(store) {
                val karim = visitor(Role.employee)
                val theirs = karim.has()
                for (role in listOf(Role.finance, Role.admin)) {
                    val stranger = visitor(role)
                    (reading + changing).forEach { call ->
                        withClue("${call.operation} as $role") {
                            call.send(stranger, theirs).problem.code shouldBe
                                ProblemCode.not_found
                        }
                    }
                    stranger.post("/claims", NewClaim("Mine now", listOf(theirs.expense))).shouldComplain(
                        "expenseIds[0]",
                        FieldProblemCode.does_not_exist,
                    )
                    stranger
                        .post("/approvals", ApproveTogether(listOf(ClaimVersion(theirs.claim, 1))))
                        .shouldComplain("claims[0].id", FieldProblemCode.does_not_exist)
                    stranger
                        .post(
                            "/payments",
                            NewPayment(listOf(theirs.claim)),
                        ).shouldComplain("claimIds[0]", FieldProblemCode.does_not_exist)
                    stranger
                        .get("/claims?scope=company")
                        .body<Page<ClaimSummary>>()
                        .items
                        .map { it.id } shouldNotContain
                        theirs.claim
                    stranger
                        .get("/expenses?scope=company")
                        .body<Page<ExpenseSummary>>()
                        .items
                        .map { it.id } shouldNotContain
                        theirs.expense
                    stranger
                        .get("/payments")
                        .body<Page<PaymentSummary>>()
                        .items
                        .map { it.id } shouldNotContain theirs.payment
                }
            }
        }

        "a visitor in finance reads the shared company and changes nothing in it" {
            service(store) {
                val shared = company()
                val meera = visitor(Role.finance)
                reading.forEach { call -> withClue(call.operation) { call.send(meera, shared).isFine() } }
                changing.forEach { call ->
                    withClue(call.operation) { call.send(meera, shared).problem.code shouldBe ProblemCode.demo_shared }
                }
                meera
                    .get("/claims?scope=company")
                    .body<Page<ClaimSummary>>()
                    .items
                    .map { it.id } shouldContain shared.claim

                // The app shows no button for what would be refused.
                val claim = meera.claim(shared.claim)
                claim.actions.shouldBeEmpty()
                claim.expenses.filter { it.editable }.shouldBeEmpty()
                meera
                    .get("/payments/${shared.payment}")
                    .body<Payment>()
                    .actions
                    .shouldBeEmpty()

                val together =
                    meera
                        .post(
                            "/approvals",
                            ApproveTogether(listOf(ClaimVersion(claim.id, claim.version))),
                        ).isFine()
                        .body<ApprovedTogether>()
                together.results.single().problem shouldBe ProblemCode.demo_shared
            }
        }

        "a visitor who is an employee or a manager does not see the claims of the shared company" {
            service(store) {
                val shared = company()
                for (role in listOf(Role.employee, Role.manager)) {
                    val somebody = visitor(role)
                    listOf("getExpense", "getClaim").forEach { operation ->
                        val call = reading.single { it.operation == operation }
                        withClue(
                            "$operation as $role",
                        ) { call.send(somebody, shared).problem.code shouldBe ProblemCode.not_found }
                    }
                }
            }
        }

        "the company itself does not see its visitors" {
            service(store) {
                val karim = visitor(Role.employee)
                val visit = karim.has()
                val bookkeeper = worksHere(Role.finance)
                reading.forEach { call ->
                    withClue(call.operation) { call.send(bookkeeper, visit).problem.code shouldBe ProblemCode.not_found }
                }
            }
        }
    })

/** A claim that waits, one expense of it, and a batch; made by the people of [this] visitor's world. */
private suspend fun Visitor.has(): Things = things(this, colleague(Role.manager), colleague(Role.finance))

/** The same in the shared company, made by its own people. */
private suspend fun ServiceScope.company(): Things {
    val manager = worksHere(Role.manager)
    return things(worksHere(Role.employee, manager.id), manager, worksHere(Role.finance, manager.id))
}

private suspend fun things(
    employee: Visitor,
    manager: Visitor,
    finance: Visitor,
): Things {
    val approved = employee.handsIn(ride(shop = "Hala Taxi"))
    manager.does(ClaimAction.approve, approved.id).isFine()
    val batch = finance.post("/payments", NewPayment(listOf(approved.id))).isFine(201).body<Payment>()
    val waiting = employee.handsIn(ride(shop = "Careem"))
    return Things(waiting.expenses.single().id, waiting.id, batch.id)
}

/** Somebody of the company itself. */
private suspend fun ServiceScope.worksHere(
    role: Role,
    manager: Uuid? = null,
): Visitor {
    val personId = Uuid.generateV7()
    store.write {
        PersonTable.insert {
            it[id] = personId
            it[worldId] = COMPANY_WORLD
            it[email] = "$personId@seventhdune.example"
            it[name] = "Rashid Karam"
            it[nameAr] = "راشد كرم"
            it[jobTitle] = "Consultant"
            it[jobTitleAr] = "مستشار"
            it[PersonTable.role] = role
            it[grade] = Grade.consultant
            it[departmentId] =
                DepartmentTable.select(DepartmentTable.id).where { DepartmentTable.code eq "FIN" }.single()[DepartmentTable.id]
            it[managerId] = manager
            it[iban] = "AE070331234567890123456"
            it[createdAt] = clock.now()
        }
    }
    return signedInAs(personId)
}
