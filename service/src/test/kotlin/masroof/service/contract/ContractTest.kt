package masroof.service.contract

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.serializer
import masroof.service.AppJson
import masroof.service.ContractCheck
import masroof.service.api.Activity
import masroof.service.api.ApprovalPage
import masroof.service.api.ApproveTogether
import masroof.service.api.ApprovedTogether
import masroof.service.api.BudgetDetail
import masroof.service.api.BudgetList
import masroof.service.api.BudgetUpdate
import masroof.service.api.CardList
import masroof.service.api.Claim
import masroof.service.api.ClaimActionRequest
import masroof.service.api.ClaimSummary
import masroof.service.api.ClaimUpdate
import masroof.service.api.CreatedPerson
import masroof.service.api.DemoSignIn
import masroof.service.api.Expense
import masroof.service.api.ExpenseCheck
import masroof.service.api.ExpenseSummary
import masroof.service.api.ExpenseUpdate
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.Health
import masroof.service.api.Home
import masroof.service.api.Me
import masroof.service.api.NewClaim
import masroof.service.api.NewComment
import masroof.service.api.NewExpense
import masroof.service.api.NewPayment
import masroof.service.api.NewPerson
import masroof.service.api.Page
import masroof.service.api.PasswordChange
import masroof.service.api.PayableList
import masroof.service.api.Payment
import masroof.service.api.PaymentActionRequest
import masroof.service.api.PaymentSummary
import masroof.service.api.Person
import masroof.service.api.PersonUpdate
import masroof.service.api.Problem
import masroof.service.api.PublicConfig
import masroof.service.api.QuarterList
import masroof.service.api.Receipt
import masroof.service.api.Reference
import masroof.service.api.RefreshRequest
import masroof.service.api.Repayment
import masroof.service.api.RepaymentPage
import masroof.service.api.RuleList
import masroof.service.api.RuleUpdate
import masroof.service.api.RuleView
import masroof.service.api.SampleRequest
import masroof.service.api.Session
import masroof.service.api.SettleRequest
import masroof.service.api.SignIn
import masroof.service.api.TransactionActionRequest
import masroof.service.api.TransactionDetail
import masroof.service.api.TransactionPage
import masroof.service.api.VatDecisionRequest
import masroof.service.api.VatReport

class ContractTest :
    StringSpec({
        val contract = Contract.load()

        fun operation(id: String) = contract.operations.first { it.id == id }

        "every example of the contract fits its schema" {
            ContractCheck.examples
                .flatMap { example ->
                    ContractCheck.problems(example.schemaPointer, example.value.toString()).map { "${example.name} $it" }
                }.shouldBeEmpty()
        }

        "our classes read every example and write the same again" {
            ContractCheck.examples.forEach { example ->
                val json = AppJson.parseToJsonElement(example.value.toString())
                val serializer = classes[example.schema] ?: error("${example.name}: no class for ${example.schema}")
                again(json, serializer) shouldBe json
            }
        }

        "the check of requests lets every example of a request pass" {
            for (operation in contract.operations.filter(Operation::takesJson)) {
                for (body in bodiesOf(operation)) operation.checkBody(body).shouldBeEmpty()
            }
        }

        "the check of requests says no exactly when a general validator does" {
            for (operation in contract.operations.filter(Operation::takesJson)) {
                val place = ContractCheck.examples.first { it.name.startsWith("${operation.id} requestBody") }.schemaPointer
                for (broken in bodiesOf(operation).flatMap(::changed)) {
                    val ours = operation.checkBody(broken).isEmpty()
                    val theirs = ContractCheck.problems(place, broken.toString()).isEmpty()
                    withClue("${operation.id}: $broken") { ours shouldBe theirs }
                }
            }
        }

        "a problem names the field, the reason and the limit" {
            val expense = bodiesOf(operation("createExpense")).first().jsonObject
            val amount = JsonObject(mapOf("amount" to JsonPrimitive(0), "currency" to JsonPrimitive("dirham")))
            val broken =
                JsonObject(
                    expense - "purpose" +
                        mapOf(
                            "amount" to amount,
                            "units" to JsonPrimitive("two"),
                            "merchant" to JsonPrimitive("x".repeat(121)),
                            "spentOn" to JsonPrimitive("2026-02-30"),
                            "paidWith" to JsonPrimitive("cash"),
                            "justification" to JsonNull,
                            "colour" to JsonPrimitive("red"),
                        ),
                )
            operation("createExpense").checkBody(broken) shouldContainExactlyInAnyOrder
                listOf(
                    FieldProblem("purpose", FieldProblemCode.required),
                    FieldProblem("amount.amount", FieldProblemCode.too_small, 1),
                    FieldProblem("amount.currency", FieldProblemCode.format),
                    FieldProblem("units", FieldProblemCode.wrong_type),
                    FieldProblem("merchant", FieldProblemCode.too_long, 120),
                    FieldProblem("spentOn", FieldProblemCode.format),
                    FieldProblem("paidWith", FieldProblemCode.not_allowed),
                    FieldProblem("justification", FieldProblemCode.required),
                    FieldProblem("colour", FieldProblemCode.unknown),
                )
        }

        "numbers and truth values in an address are read as what the contract expects" {
            val list = operation("listExpenses")
            list.checkQuery(mapOf("page" to "2", "claimed" to "false", "claimState" to "draft")).shouldBeEmpty()
            list.checkQuery(
                mapOf("page" to "0", "claimed" to "no", "claimState" to "lost", "colour" to "red"),
            ) shouldContainExactlyInAnyOrder
                listOf(
                    FieldProblem("page", FieldProblemCode.too_small, 1),
                    FieldProblem("claimed", FieldProblemCode.wrong_type),
                    FieldProblem("claimState", FieldProblemCode.not_allowed),
                    FieldProblem("colour", FieldProblemCode.unknown),
                )
        }
    }) {
    private companion object {
        fun <T> again(
            json: JsonElement,
            serializer: KSerializer<T>,
        ): JsonElement = AppJson.encodeToJsonElement(serializer, AppJson.decodeFromJsonElement(serializer, json))

        fun bodiesOf(operation: Operation): List<JsonElement> =
            ContractCheck.examples
                .filter { it.name.startsWith("${operation.id} requestBody") }
                .map { AppJson.parseToJsonElement(it.value.toString()) }

        /** The same body with one thing wrong or at least different, for every field at every depth. */
        fun changed(body: JsonElement): List<JsonElement> {
            if (body !is JsonObject) return listOf(JsonNull, JsonPrimitive("text"), JsonPrimitive(-1), JsonPrimitive(true))
            val deeper = body.flatMap { (name, value) -> changed(value).map { JsonObject(body + (name to it)) } }
            val missing = body.keys.map { JsonObject(body - it) }
            return deeper + missing + JsonObject(body + ("surprise" to JsonPrimitive(1)))
        }

        /** The class for each schema that is a whole request or answer. */
        val classes: Map<String, KSerializer<*>> =
            mapOf(
                "ActivityPage" to serializer<Page<Activity>>(),
                "ApprovalPage" to serializer<ApprovalPage>(),
                "ApproveTogether" to serializer<ApproveTogether>(),
                "ApprovedTogether" to serializer<ApprovedTogether>(),
                "BudgetDetail" to serializer<BudgetDetail>(),
                "BudgetList" to serializer<BudgetList>(),
                "BudgetUpdate" to serializer<BudgetUpdate>(),
                "CardList" to serializer<CardList>(),
                "Claim" to serializer<Claim>(),
                "ClaimActionRequest" to serializer<ClaimActionRequest>(),
                "ClaimPage" to serializer<Page<ClaimSummary>>(),
                "ClaimUpdate" to serializer<ClaimUpdate>(),
                "Config" to serializer<PublicConfig>(),
                "CreatedPerson" to serializer<CreatedPerson>(),
                "DemoSignIn" to serializer<DemoSignIn>(),
                "Expense" to serializer<Expense>(),
                "ExpenseCheck" to serializer<ExpenseCheck>(),
                "ExpensePage" to serializer<Page<ExpenseSummary>>(),
                "ExpenseUpdate" to serializer<ExpenseUpdate>(),
                "Health" to serializer<Health>(),
                "Home" to serializer<Home>(),
                "Me" to serializer<Me>(),
                "NewClaim" to serializer<NewClaim>(),
                "NewComment" to serializer<NewComment>(),
                "NewExpense" to serializer<NewExpense>(),
                "NewPayment" to serializer<NewPayment>(),
                "NewPerson" to serializer<NewPerson>(),
                "PasswordChange" to serializer<PasswordChange>(),
                "PayableList" to serializer<PayableList>(),
                "Payment" to serializer<Payment>(),
                "PaymentActionRequest" to serializer<PaymentActionRequest>(),
                "PaymentPage" to serializer<Page<PaymentSummary>>(),
                "Person" to serializer<Person>(),
                "PersonPage" to serializer<Page<Person>>(),
                "PersonUpdate" to serializer<PersonUpdate>(),
                "Problem" to serializer<Problem>(),
                "QuarterList" to serializer<QuarterList>(),
                "Receipt" to serializer<Receipt>(),
                "Reference" to serializer<Reference>(),
                "RefreshRequest" to serializer<RefreshRequest>(),
                "Repayment" to serializer<Repayment>(),
                "RepaymentPage" to serializer<RepaymentPage>(),
                "Rule" to serializer<RuleView>(),
                "RuleList" to serializer<RuleList>(),
                "RuleUpdate" to serializer<RuleUpdate>(),
                "SampleRequest" to serializer<SampleRequest>(),
                "Session" to serializer<Session>(),
                "SettleRequest" to serializer<SettleRequest>(),
                "SignIn" to serializer<SignIn>(),
                "TransactionActionRequest" to serializer<TransactionActionRequest>(),
                "TransactionDetail" to serializer<TransactionDetail>(),
                "TransactionPage" to serializer<TransactionPage>(),
                "VatDecisionRequest" to serializer<VatDecisionRequest>(),
                "VatReport" to serializer<VatReport>(),
            )
    }
}
