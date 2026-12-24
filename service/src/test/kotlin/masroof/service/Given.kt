package masroof.service

import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimState
import masroof.core.expense.Invoice
import masroof.core.expense.PaidWith
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.service.api.Claim
import masroof.service.api.ClaimActionRequest
import masroof.service.api.Client
import masroof.service.api.Expense
import masroof.service.api.ExpenseUpdate
import masroof.service.api.FieldProblemCode
import masroof.service.api.Me
import masroof.service.api.NewClaim
import masroof.service.api.NewExpense
import masroof.service.api.ReadingState
import masroof.service.api.TransactionState
import masroof.service.db.CardTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.db.RepaymentTable
import masroof.service.db.WorldTable
import masroof.service.session.Sessions
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import java.security.MessageDigest
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid

/*
 * What many tests need before they begin: somebody has spent something, a claim is with the manager. All of it comes in as from the app.
 */

/** The categories of V2__reference_data.sql. */
object Categories {
    val clientMeal = of(301)
    val hotel = of(303)
    val taxi = of(305)
    val office = of(308)
    val equipment = of(309)
    val fine = of(314)

    private fun of(number: Int): Uuid = Uuid.parse("01a2a7ec-2200-7000-8000-000000000$number")
}

/** A ride that no rule has anything to say about: small enough to need no receipt, on a working day. */
fun ride(
    fils: Long = 4_200,
    on: String = "2026-12-22",
    shop: String = "Careem",
    id: Uuid = Uuid.generateV7(),
    currency: Currency = Currency.AED,
    categoryId: Uuid? = Categories.taxi,
    paidWith: PaidWith = PaidWith.own_money,
    purpose: String = "To the client in Business Bay",
    receiptId: Uuid? = null,
    units: Int = 1,
    attendees: String = "",
    invoice: Invoice = Invoice.none,
    justification: String = "",
    capturedAt: Instant = Instant.parse("2026-12-22T10:15:00Z"),
): NewExpense =
    NewExpense(
        id = id,
        capturedAt = capturedAt,
        merchant = shop,
        spentOn = LocalDate.parse(on),
        amount = Money(fils, currency),
        categoryId = categoryId,
        purpose = purpose,
        paidWith = paidWith,
        paidInCash = false,
        units = units,
        attendees = attendees,
        invoice = invoice,
        justification = justification,
        receiptId = receiptId,
    )

/** Something that costs more than a manager may approve alone. */
suspend fun large(
    who: Visitor,
    fils: Long = 520_000,
    shop: String = "Sharaf DG",
): NewExpense = ride(fils = fils, shop = shop, categoryId = Categories.equipment, receiptId = who.hasReceipt())

/** The form with what is saved in it, as the app sends it back when nothing was changed. */
fun Expense.unchanged(): ExpenseUpdate =
    ExpenseUpdate(
        version = version,
        merchant = merchant,
        spentOn = spentOn,
        amount = amount,
        categoryId = categoryId,
        purpose = purpose,
        paidWith = paidWith,
        paidInCash = paidInCash,
        units = units,
        attendees = attendees,
        invoice = invoice,
        justification = justification,
        receiptId = receiptId,
    )

/** The same form for an expense that is there already. */
fun NewExpense.asChange(version: Int): ExpenseUpdate =
    ExpenseUpdate(
        version = version,
        merchant = merchant,
        spentOn = spentOn,
        amount = amount,
        categoryId = categoryId,
        purpose = purpose,
        paidWith = paidWith,
        paidInCash = paidInCash,
        units = units,
        attendees = attendees,
        invoice = invoice,
        justification = justification,
        receiptId = receiptId,
    )

suspend fun Visitor.spends(expense: NewExpense = ride()): Expense = post("/expenses", expense).isFine(201).body()

suspend fun Visitor.expense(id: Uuid): Expense = get("/expenses/$id").isFine().body()

suspend fun Visitor.claim(id: Uuid): Claim = get("/claims/$id").isFine().body()

suspend fun Visitor.collects(
    vararg expenses: Expense,
    title: String = "Client visits, December",
): Claim = post("/claims", NewClaim(title, expenses.map(Expense::id))).isFine(201).body()

/** Does something with the claim as it is now. */
suspend fun Visitor.does(
    action: ClaimAction,
    claimId: Uuid,
    reason: String = "",
): Reply {
    // The version is asked from the database, because not everybody who tries something may read the claim.
    val version =
        scope.store.read { ClaimTable.select(ClaimTable.version).where { ClaimTable.id eq claimId }.single()[ClaimTable.version] }
    return post("/claims/$claimId/actions", ClaimActionRequest(action, reason, version))
}

/** A claim of this person that lies on the table of the manager. */
suspend fun Visitor.handsIn(
    vararg expenses: NewExpense = arrayOf(ride()),
    title: String = "Client visits, December",
): Claim {
    val claim = collects(*expenses.map { spends(it) }.toTypedArray(), title = title)
    return does(ClaimAction.submit, claim.id).isFine().body<Claim>().also { it.state shouldBe ClaimState.submitted }
}

/** A receipt that lies ready for an expense. `print` makes two of them look like the same file. */
suspend fun Visitor.hasReceipt(print: String = Uuid.random().toString()): Uuid {
    val receiptId = Uuid.generateV7()
    scope.store.write {
        val world =
            PersonTable
                .select(
                    PersonTable.worldId,
                ).where { PersonTable.id eq this@hasReceipt.id }
                .single()[PersonTable.worldId]
        ReceiptTable.insert {
            it[id] = receiptId
            it[worldId] = world
            it[ownerId] = this@hasReceipt.id
            // Nobody could read it: a reading is not what these tests are about.
            it[state] = ReadingState.failed
            it[mediaType] = "image/jpeg"
            it[sizeBytes] = 1_000
            it[width] = 600
            it[height] = 900
            it[pages] = 1
            it[sha256] = MessageDigest.getInstance("SHA-256").digest(print.toByteArray())
            it[fileKey] = "test/$receiptId"
            it[capturedAt] = scope.clock.now()
            it[createdAt] = scope.clock.now()
        }
    }
    return receiptId
}

fun Reply.isFine(expected: Int = 200): Reply = also { withClue(text.take(600)) { status shouldBe expected } }

/** The same person with a new session, for a test that lets days go by. The visit lasts as long as the test needs it. */
suspend fun Visitor.again(): Visitor {
    scope.store.write {
        val world =
            PersonTable
                .select(
                    PersonTable.worldId,
                ).where { PersonTable.id eq this@again.id }
                .single()[PersonTable.worldId]
        WorldTable.update({ WorldTable.id eq world }) { it[endsAt] = scope.clock.now() + 365.days }
    }
    return scope.signedInAs(id)
}

/** A session without a door in front of it. */
suspend fun ServiceScope.signedInAs(personId: Uuid): Visitor {
    val tokens = store.write { koin.get<Sessions>().begin(personId, Client.native, worldEndsAt = null) }
    val me = Visitor(this, tokens.access, me = null).get("/me").isFine().body<Me>()
    return Visitor(this, tokens.access, me)
}

/** Private spending with the company's card that this person still owes. */
suspend fun Visitor.owes(
    fils: Long,
    since: Instant = scope.clock.now(),
): Uuid {
    val repaymentId = Uuid.generateV7()
    scope.store.write {
        val world = PersonTable.select(PersonTable.worldId).where { PersonTable.id eq this@owes.id }.single()[PersonTable.worldId]
        val cardId = Uuid.generateV7()
        CardTable.insert {
            it[id] = cardId
            it[worldId] = world
            it[holderId] = this@owes.id
            it[label] = "Travel"
            it[last4] = "4417"
            it[monthlyLimitFils] = 1_000_000
        }
        val transactionId = Uuid.generateV7()
        CardTransactionTable.insert {
            it[id] = transactionId
            it[worldId] = world
            it[CardTransactionTable.cardId] = cardId
            it[holderId] = this@owes.id
            it[bankReference] = transactionId.toString().take(20)
            it[merchant] = "Supermarket"
            it[merchantKey] = "supermarket"
            it[happenedOn] = LocalDate(2026, 12, 20)
            it[currency] = Currency.AED
            it[amountMinor] = fils
            it[billedFils] = fils
            it[feeFils] = 0
            it[state] = TransactionState.private
            it[createdAt] = since
        }
        RepaymentTable.insert {
            it[id] = repaymentId
            it[worldId] = world
            it[personId] = this@owes.id
            it[RepaymentTable.transactionId] = transactionId
            it[amountFils] = fils
            it[createdAt] = since
        }
    }
    return repaymentId
}

/** The form that was sent is wrong at this field. */
fun Reply.shouldComplain(
    field: String,
    code: FieldProblemCode,
) {
    withClue(text.take(600)) {
        status shouldBe 422
        problem.errors.shouldNotBeNull().map { it.field to it.code } shouldContain (field to code)
    }
}
