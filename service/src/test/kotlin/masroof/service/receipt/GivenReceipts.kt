package masroof.service.receipt

import kotlinx.datetime.LocalDate
import masroof.core.claim.ClaimState
import masroof.core.expense.Grade
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.money.Currency
import masroof.core.receipt.InvoiceKind
import masroof.core.vat.VatStatus
import masroof.service.Visitor
import masroof.service.api.ReadingState
import masroof.service.api.SampleId
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.ClaimTable
import masroof.service.db.DepartmentTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.db.Store
import masroof.service.drawing.ReceiptArtist
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.random.Random
import kotlin.time.Instant
import kotlin.uuid.Uuid

private val moment = Instant.parse("2026-12-23T09:00:00Z")

/** Puts the receipt into an expense and the expense into a claim that waits for the manager. */
internal suspend fun handIn(
    store: Store,
    person: Visitor,
    receiptId: Uuid,
) = store.write {
    val world =
        PersonTable
            .select(PersonTable.worldId)
            .where { PersonTable.id eq person.id }
            .single()[PersonTable.worldId]
    val expense = handedIn(world, person.id)
    ReceiptTable.update({ ReceiptTable.id eq receiptId }) { it[expenseId] = expense }
}

/** A receipt of the shared company: it is kept as data only. */
internal fun companyReceipt(
    receiptId: Uuid,
    today: LocalDate,
) {
    val somebody = Uuid.random()
    PersonTable.insert {
        it[id] = somebody
        it[worldId] = COMPANY_WORLD
        it[email] = "$somebody@seventhdune.example"
        it[name] = "Somebody"
        it[nameAr] = "شخص"
        it[jobTitle] = "Consultant"
        it[jobTitleAr] = "مستشار"
        it[role] = Role.employee
        it[grade] = Grade.consultant
        it[departmentId] = anyDepartment()
        it[createdAt] = moment
    }
    val expense = handedIn(COMPANY_WORLD, somebody)
    val drawing = Samples.receipt(SampleId.karak, today)
    ReceiptTable.insert {
        it[id] = receiptId
        it[worldId] = COMPANY_WORLD
        it[ownerId] = somebody
        it[expenseId] = expense
        it[state] = ReadingState.failed
        it[mediaType] = "image/jpeg"
        it[sizeBytes] = 0
        it[width] = ReceiptArtist.WIDTH
        it[height] = ReceiptArtist.heightOf(drawing.paper)
        it[pages] = 1
        it[ReceiptTable.drawing] = drawing
        it[capturedAt] = moment
        it[createdAt] = moment
    }
}

private fun anyDepartment(): Uuid = DepartmentTable.select(DepartmentTable.id).limit(1).single()[DepartmentTable.id]

private fun handedIn(
    world: Uuid,
    owner: Uuid,
): Uuid {
    val claim = Uuid.random()
    ClaimTable.insert {
        it[id] = claim
        it[worldId] = world
        it[ownerId] = owner
        it[number] = "C-2026-${Random.nextInt(10_000, 100_000)}"
        it[title] = "December"
        it[state] = ClaimState.submitted
        it[submittedAt] = moment
        it[createdAt] = moment
        it[updatedAt] = moment
    }
    val expense = Uuid.random()
    ExpenseTable.insert {
        it[id] = expense
        it[worldId] = world
        it[ownerId] = owner
        it[claimId] = claim
        it[departmentId] = anyDepartment()
        it[merchant] = "Karak House"
        it[merchantKey] = "karak house"
        it[spentOn] = LocalDate(2026, 12, 22)
        it[purpose] = "Tea"
        it[attendees] = ""
        it[justification] = ""
        it[units] = 1
        it[paidWith] = PaidWith.own_money
        it[paidInCash] = false
        it[currency] = Currency.AED
        it[amountMinor] = 1800
        it[rateMicro] = 1_000_000
        it[rateDay] = LocalDate(2026, 12, 22)
        it[amountFils] = 1800
        it[invoiceKind] = InvoiceKind.none
        it[invoiceNumber] = ""
        it[invoiceTrn] = ""
        it[vatStatus] = VatStatus.no_vat
        it[vatFils] = 0
        it[reclaimedFils] = 0
        it[vatReasons] = emptyList()
        it[capturedAt] = moment
        it[createdAt] = moment
        it[updatedAt] = moment
    }
    return expense
}
