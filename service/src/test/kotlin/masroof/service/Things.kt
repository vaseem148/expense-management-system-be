package masroof.service

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import masroof.core.claim.ClaimState
import masroof.core.expense.Grade
import masroof.core.expense.Invoice
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.service.api.Client
import masroof.service.api.Expense
import masroof.service.api.ExpenseFields
import masroof.service.api.ExpenseUpdate
import masroof.service.api.Me
import masroof.service.api.NewExpense
import masroof.service.api.ReadingState
import masroof.service.card.BankLine
import masroof.service.card.CardFeed
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.CardTable
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.expense.Expenses
import masroof.service.expense.Sight
import masroof.service.money.DailyRates
import masroof.service.session.Caller
import masroof.service.session.Sessions
import masroof.service.session.WorldMaker
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.koin.dsl.module
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.uuid.Uuid

/*
 * Things for tests that are about something else: people, cards, payments of the bank, expenses, claims in any state. They go into the
 * database directly or through the classes of the service, not through its addresses.
 */

fun aed(amount: String): Money = money(amount, Currency.AED)

fun usd(amount: String): Money = money(amount, Currency.USD)

private fun money(
    amount: String,
    currency: Currency,
): Money = Money(amount.toBigDecimal().movePointRight(currency.decimals).longValueExact(), currency)

/** The ids of V2__reference_data.sql. */
enum class Kind(
    private val end: Int,
) {
    client_meal(301),
    travel_meal(302),
    hotel(303),
    taxi(305),
    software(307),
    office(308),
    equipment(309),
    phone(310),
    other(315), ;

    val id: Uuid get() = Uuid.parse("01a2a7ec-2200-7000-8000-000000000$end")
}

enum class Department(
    private val end: Int,
) {
    strategy(201),
    technology(202),
    operations(203),
    people(205),
    finance(206), ;

    val id: Uuid get() = Uuid.parse("01a2a7ec-2200-7000-8000-000000000$end")
}

/** A world with one person for each role: the manager in one department with the employee, finance and the administrator in others. Nothing else. */
object EmptyWorld : WorldMaker {
    override fun fill(
        worldId: Uuid,
        role: Role,
        now: Instant,
    ): Uuid {
        val manager = person(worldId, Role.manager, Department.strategy, null, now)
        val others =
            mapOf(Role.employee to Department.strategy, Role.finance to Department.finance, Role.admin to Department.people)
                .mapValues { (each, department) -> person(worldId, each, department, manager, now) }
        return (others + (Role.manager to manager)).getValue(role)
    }

    fun person(
        worldId: Uuid,
        role: Role,
        department: Department,
        managerId: Uuid?,
        now: Instant,
        name: String = role.name.replaceFirstChar(Char::uppercase) + " " + Uuid.random().toString().take(4),
    ): Uuid {
        val id = Uuid.generateV7()
        PersonTable.insert {
            it[PersonTable.id] = id
            it[PersonTable.worldId] = worldId
            it[email] = "$id@seventhdune.example"
            it[PersonTable.name] = name
            it[nameAr] = "شخص"
            it[jobTitle] = "Somebody"
            it[jobTitleAr] = "شخص ما"
            it[PersonTable.role] = role
            it[grade] = Grade.consultant
            it[departmentId] = department.id
            it[PersonTable.managerId] = managerId
            it[iban] = "AE070331234567890123456"
            it[createdAt] = now
        }
        return id
    }
}

/** For `service(store, replacements = emptyWorlds) { }`. */
val emptyWorlds = module { single<WorldMaker> { EmptyWorld } }

/** Somebody of the company that all visitors see. */
suspend fun ServiceScope.colleagueOfAll(
    role: Role = Role.employee,
    department: Department = Department.strategy,
    managerId: Uuid? = null,
): Uuid = store.write { EmptyWorld.person(COMPANY_WORLD, role, department, managerId, clock.now()) }

/** This person with a device of their own, whatever world they belong to. */
suspend fun ServiceScope.signedIn(personId: Uuid): Visitor {
    val token = store.write { koin.get<Sessions>().begin(personId, Client.native, worldEndsAt = null) }.access
    return Visitor(this, token, Visitor(this, token, me = null).get("/me").body<Me>())
}

suspend fun ServiceScope.card(holderId: Uuid): Uuid =
    store.write {
        val id = Uuid.generateV7()
        CardTable.insert {
            it[CardTable.id] = id
            it[worldId] = worldOf(holderId)
            it[CardTable.holderId] = holderId
            it[label] = "Business Visa"
            it[last4] = "4821"
            it[monthlyLimitFils] = 2_000_000
        }
        id
    }

/** A payment as the bank reports it. */
suspend fun ServiceScope.paid(
    cardId: Uuid,
    amount: Money,
    merchant: String = "SAFFRON TABLE RESTAU DXB",
    on: String = "2026-12-22",
    billed: Money = amount,
    fee: Money = aed("0"),
    postedOn: String? = null,
): Uuid {
    val id = Uuid.generateV7()
    val day = LocalDate.parse(on)
    val line =
        BankLine(
            id,
            cardId,
            "bank-$id",
            merchant,
            "AE",
            day,
            postedOn?.let(LocalDate::parse) ?: day.plus(DatePeriod(days = 1)),
            amount,
            billed,
            fee,
        )
    store.write { CardFeed(clock).record(this, line) }
    return id
}

/** A receipt that nobody could read. For a question about the evidence it is enough that it is there. */
suspend fun ServiceScope.receipt(ownerId: Uuid): Uuid =
    store.write {
        val id = Uuid.generateV7()
        ReceiptTable.insert {
            it[ReceiptTable.id] = id
            it[worldId] = worldOf(ownerId)
            it[ReceiptTable.ownerId] = ownerId
            it[state] = ReadingState.failed
            it[mediaType] = "image/jpeg"
            it[sizeBytes] = 1_000
            it[width] = 800
            it[height] = 1_600
            it[pages] = 1
            it[sha256] = Random.nextBytes(32)
            it[fileKey] = "test/$id"
            it[capturedAt] = clock.now()
            it[createdAt] = clock.now()
        }
        id
    }

/** An expense that this person has just captured. */
suspend fun ServiceScope.spent(
    ownerId: Uuid,
    amount: Money,
    merchant: String = "Saffron Table Restaurant",
    on: String = "2026-12-22",
    paidWith: PaidWith = PaidWith.company_card,
    kind: Kind? = Kind.travel_meal,
    invoice: Invoice = Invoice.none,
    inCash: Boolean = false,
    receiptId: Uuid? = null,
): Expense =
    store.write {
        val wanted =
            NewExpense(
                id = Uuid.generateV7(),
                capturedAt = clock.now(),
                merchant = merchant,
                spentOn = LocalDate.parse(on),
                amount = amount,
                categoryId = kind?.id,
                purpose = "Visit in Abu Dhabi",
                paidWith = paidWith,
                paidInCash = inCash,
                units = 1,
                attendees = "",
                invoice = invoice,
                justification = "",
                receiptId = receiptId,
            )
        Expenses(clock, DailyRates).create(this, sightOf(ownerId), wanted).expense
    }

suspend fun ServiceScope.changed(
    expense: Expense,
    change: (ExpenseUpdate) -> ExpenseUpdate,
): Expense =
    store.write {
        Expenses(clock, DailyRates).update(this, sightOf(expense.owner.id), expense.id, change(expense.asUpdate()))
    }

suspend fun ServiceScope.deleted(expense: Expense) {
    store.write { Expenses(clock, DailyRates).delete(this, sightOf(expense.owner.id), expense.id, expense.version) }
}

suspend fun ServiceScope.expense(id: Uuid): Expense =
    store.read {
        val owner = ExpenseTable.select(ExpenseTable.ownerId).where { ExpenseTable.id eq id }.single()[ExpenseTable.ownerId]
        Expenses(clock, DailyRates).show(this, sightOf(owner), id)
    }

/** These expenses in a claim that has come as far as [state], without anybody having clicked. */
suspend fun ServiceScope.claimed(
    vararg expenses: Expense,
    state: ClaimState = ClaimState.draft,
    decidedAt: Instant? = clock.now(),
    submittedAt: Instant = clock.now() - 1.days,
): Uuid =
    store.write {
        val claimId = Uuid.generateV7()
        val owner = expenses.first().owner.id
        val isDecided = state !in setOf(ClaimState.draft, ClaimState.submitted, ClaimState.finance_review)
        ClaimTable.insert {
            it[id] = claimId
            it[worldId] = worldOf(owner)
            it[ownerId] = owner
            it[title] = "Client visit"
            it[ClaimTable.state] = state
            if (state != ClaimState.draft) {
                it[number] = "C-2026-%05d".format(numbers.incrementAndGet())
                it[ClaimTable.submittedAt] = submittedAt
            }
            if (isDecided) {
                it[ClaimTable.decidedAt] = decidedAt
                it[managerBy] = managerOf(owner, clock.now())
                it[managerAt] = decidedAt
            }
            it[createdAt] = submittedAt
            it[updatedAt] = clock.now()
        }
        ExpenseTable.update({ ExpenseTable.id inList expenses.map(Expense::id) }) { it[ExpenseTable.claimId] = claimId }
        claimId
    }

private val numbers = AtomicInteger()

private fun Expense.asUpdate(): ExpenseUpdate {
    val fields: ExpenseFields = this
    return ExpenseUpdate(
        version = version,
        merchant = fields.merchant,
        spentOn = fields.spentOn,
        amount = fields.amount,
        categoryId = fields.categoryId,
        purpose = fields.purpose,
        paidWith = fields.paidWith,
        paidInCash = fields.paidInCash,
        units = fields.units,
        attendees = fields.attendees,
        invoice = fields.invoice,
        justification = fields.justification,
        receiptId = fields.receiptId,
    )
}

/** Who approves for this person: the manager, somebody else of the same world, or a manager who comes for it. */
private fun managerOf(
    personId: Uuid,
    now: Instant,
): Uuid {
    val row = PersonTable.selectAll().where { PersonTable.id eq personId }.single()
    val colleagues =
        PersonTable
            .select(PersonTable.id)
            .where {
                PersonTable.worldId eq row[PersonTable.worldId]
            }.map { it[PersonTable.id] }
    return row[PersonTable.managerId] ?: colleagues.firstOrNull { it != personId }
        ?: EmptyWorld.person(row[PersonTable.worldId], Role.manager, Department.strategy, managerId = null, now)
}

private fun worldOf(personId: Uuid): Uuid =
    PersonTable.select(PersonTable.worldId).where { PersonTable.id eq personId }.single()[PersonTable.worldId]

private fun sightOf(personId: Uuid): Sight =
    PersonTable.selectAll().where { PersonTable.id eq personId }.single().let {
        Sight(personId, it[PersonTable.worldId], it[PersonTable.role])
    }

/** The person as the service sees them during a request. */
fun callerOf(personId: Uuid): Caller =
    PersonTable.selectAll().where { PersonTable.id eq personId }.single().let {
        Caller(personId, it[PersonTable.worldId], it[PersonTable.role], it[PersonTable.departmentId], sessionId = Uuid.random())
    }
