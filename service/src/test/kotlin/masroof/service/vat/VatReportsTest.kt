package masroof.service.vat

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpHeaders
import masroof.core.claim.ClaimState
import masroof.core.expense.Invoice
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.receipt.InvoiceKind
import masroof.core.vat.VatBasis
import masroof.core.vat.VatReason
import masroof.core.vat.VatReasonCode
import masroof.core.vat.VatStatus
import masroof.service.Kind
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.Expense
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.QuarterList
import masroof.service.api.VatDecisionRequest
import masroof.service.api.VatDecisionWanted
import masroof.service.api.VatLine
import masroof.service.api.VatReport
import masroof.service.claimed
import masroof.service.colleagueOfAll
import masroof.service.db.ExpenseTable
import masroof.service.receipt
import masroof.service.service
import masroof.service.spent
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.random.Random
import kotlin.uuid.Uuid

private suspend fun Visitor.quarter(
    quarter: String = "2026-Q4",
    query: String = "",
): VatReport = get("/vat/quarters/$quarter?$query").body()

private suspend fun Visitor.decide(
    id: Uuid,
    decision: VatDecisionWanted,
    note: String = "Project car",
    version: Int = 1,
) = put("/expenses/$id/vat", VatDecisionRequest(decision, note, version))

/** An approved expense whose VAT was judged like this. */
private suspend fun ServiceScope.line(
    owner: Uuid,
    amount: String,
    vat: String,
    status: VatStatus,
    on: String = "2026-11-10",
    kind: Kind = Kind.office,
    merchant: String = "Dune Stationery",
    state: ClaimState = ClaimState.approved,
): Expense {
    val expense = spent(owner, aed(amount), merchant, on, PaidWith.own_money, kind)
    claimed(expense, state = state)
    store.write {
        ExpenseTable.update({ ExpenseTable.id eq expense.id }) {
            it[vatStatus] = status
            it[vatFils] = aed(vat).amount
            it[reclaimedFils] = if (status == VatStatus.recoverable) aed(vat).amount else 0
            it[vatReasons] = listOf(VatReason(VatReasonCode.evidence_ok, VatBasis.law, "Art. 54(1)(a)"))
        }
    }
    return expense
}

class VatReportsTest :
    StringSpec({
        "the sums are the sums of the lines, whatever is asked for" {
            TestDatabase.create().use { store ->
                service(store) {
                    val dice = Random(7)
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee)
                    val sara = colleagueOfAll()
                    val statuses = VatStatus.entries
                    repeat(45) { index ->
                        val fils = dice.nextInt(1_000, 90_000)
                        line(
                            owner = if (index % 5 == 0) sara else karim.id,
                            amount = "%.2f".format(java.util.Locale.ROOT, fils / 100.0),
                            vat = "%.2f".format(java.util.Locale.ROOT, fils / 21 / 100.0),
                            status = statuses.random(dice),
                            on = "2026-${dice.nextInt(9, 13).toString().padStart(2, '0')}-0${dice.nextInt(1, 10)}",
                            kind = listOf(Kind.office, Kind.software, Kind.hotel).random(dice),
                            state =
                                listOf(
                                    ClaimState.approved,
                                    ClaimState.paid,
                                    ClaimState.closed,
                                    ClaimState.rejected,
                                ).random(dice),
                        )
                    }
                    val first = meera.quarter(query = "limit=7")
                    val pages = (first.total + 6) / 7
                    val all = (1..pages).flatMap { meera.quarter(query = "limit=7&page=$it").items }
                    all.size shouldBe first.total
                    all.map(VatLine::expenseId).distinct().size shouldBe all.size
                    all.map { it.spentOn } shouldBe all.map { it.spentOn }.sortedDescending()

                    fun of(status: VatStatus) = all.filter { it.vat.status == status }
                    first.sums.lines shouldBe all.size
                    first.sums.reclaimed.count shouldBe of(VatStatus.recoverable).size
                    first.sums.reclaimed.total.amount shouldBe all.sumOf { it.vat.reclaimed.amount }
                    first.sums.blocked.total.amount shouldBe of(VatStatus.blocked).sumOf { it.vat.onReceipt.amount }
                    first.sums.evidenceMissing.count shouldBe of(VatStatus.evidence_missing).size
                    first.sums.review.total.amount shouldBe of(VatStatus.review).sumOf { it.vat.onReceipt.amount }
                    first.categories.sumOf { it.reclaimed.amount } shouldBe first.sums.reclaimed.total.amount
                    first.categories.sumOf { it.lost.amount } shouldBe
                        all.sumOf { it.vat.onReceipt.amount - it.vat.reclaimed.amount }
                    for (category in first.categories) {
                        val its = all.filter { it.categoryId == category.categoryId }
                        category.reclaimed.amount shouldBe its.sumOf { it.vat.reclaimed.amount }
                    }

                    // A filter changes the lines and never the sums.
                    for (query in listOf(
                        "status=blocked",
                        "categoryId=${Kind.hotel.id}",
                        "q=stationery",
                        "q=nothing",
                        "page=9",
                    )) {
                        meera.quarter(query = query).sums shouldBe first.sums
                    }
                    meera.quarter(query = "status=blocked&limit=100").items.map { it.expenseId } shouldBe
                        of(VatStatus.blocked).map { it.expenseId }
                    meera.quarter(query = "categoryId=${Kind.hotel.id}").total shouldBe
                        all.count { it.categoryId == Kind.hotel.id }
                    meera.quarter(query = "q=nothing").total shouldBe 0
                    all.filter { it.demoShared }.map { it.owner.id }.distinct() shouldContainExactly listOf(sara)

                    // The file has the same lines and the same sums.
                    val rows =
                        meera
                            .get("/vat/quarters/2026-Q4/csv")
                            .text
                            .trim()
                            .lines()
                            .drop(1)
                            .map { it.trim().split(",") }
                    rows.size shouldBe all.size
                    rows.sumOf { it[10].toBigDecimal() } shouldBe
                        first.sums.reclaimed.total.amount
                            .toBigDecimal()
                            .movePointLeft(2)
                    rows.sumOf { it[8].toBigDecimal() + it[9].toBigDecimal() }.toPlainString() shouldBe
                        all
                            .sumOf { it.net.amount + it.vat.onReceipt.amount }
                            .toBigDecimal()
                            .movePointLeft(2)
                            .toPlainString()
                }
            }
        }

        "what somebody can decide about comes first among the lines that wait for it, and only there" {
            TestDatabase.create().use { store ->
                service(store) {
                    val meera = visitor(Role.finance)
                    val sara = colleagueOfAll()
                    val own = meera.colleague(Role.employee).id
                    val old = line(own, "210.00", "10.00", VatStatus.review, on = "2026-10-05", kind = Kind.phone).id
                    val shared = line(sara, "105.00", "5.00", VatStatus.review, on = "2026-12-01", kind = Kind.phone).id
                    val new = line(own, "105.00", "5.00", VatStatus.review, on = "2026-11-05", kind = Kind.phone).id
                    meera.quarter(query = "status=review").items.map { it.expenseId } shouldContainExactly
                        listOf(new, old, shared)
                    meera.quarter(query = "status=review&limit=1&page=3").items.map { it.expenseId } shouldContainExactly
                        listOf(shared)
                    meera.quarter().items.map { it.expenseId } shouldContainExactly listOf(shared, new, old)
                }
            }
        }

        "a line is approved, of this quarter, with VAT, and of the own company" {
            TestDatabase.create().use { store ->
                service(store) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee).id
                    val hotel =
                        line(karim, "1050.00", "50.00", VatStatus.recoverable, kind = Kind.hotel, merchant = "Marina Grid Hotel")
                    line(karim, "10.00", "0.00", VatStatus.no_vat, kind = Kind.taxi)
                    line(karim, "10.50", "0.50", VatStatus.recoverable, on = "2026-09-30")
                    line(karim, "21.00", "1.00", VatStatus.recoverable, state = ClaimState.submitted)
                    line(karim, "31.50", "1.50", VatStatus.recoverable, state = ClaimState.rejected)
                    val report = meera.quarter()
                    val shown = report.items.single()
                    shown.expenseId shouldBe hotel.id
                    shown.net shouldBe aed("1000.00")
                    shown.vat.reclaimed shouldBe aed("50.00")
                    report.sums.running shouldBe true
                    report.sums.startsOn.toString() shouldBe "2026-10-01"
                    meera
                        .quarter("2026-Q3")
                        .sums.reclaimed.total shouldBe aed("0.50")
                    meera.quarter("2026-Q3").sums.running shouldBe false
                    meera
                        .get("/vat/quarters")
                        .body<QuarterList>()
                        .items
                        .map { it.quarter } shouldContainExactly
                        listOf("2026-Q4", "2026-Q3")

                    visitor(Role.finance).quarter().total shouldBe 0
                    visitor(Role.finance)
                        .get("/vat/quarters")
                        .body<QuarterList>()
                        .items
                        .map { it.quarter } shouldContainExactly
                        listOf("2026-Q4")
                    val employee = meera.colleague(Role.employee)
                    for (path in listOf("/vat/quarters", "/vat/quarters/2026-Q4", "/vat/quarters/2026-Q4/csv")) {
                        employee.get(path).problem.code shouldBe ProblemCode.forbidden
                        meera
                            .colleague(Role.manager)
                            .get(path)
                            .problem.code shouldBe ProblemCode.forbidden
                        nobody.get(path).problem.code shouldBe ProblemCode.signed_out
                    }
                    meera.get("/vat/quarters/2026-Q5").problem.code shouldBe ProblemCode.invalid
                }
            }
        }

        "the file opens in Excel and runs nothing" {
            TestDatabase.create().use { store ->
                service(store) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee).id
                    line(karim, "105.00", "5.00", VatStatus.recoverable, merchant = "=HYPERLINK(\"http://bad.example\",\"Open\")")
                    val reply = meera.get("/vat/quarters/2026-Q4/csv")
                    reply.headers[HttpHeaders.ContentType].shouldNotBeNull() shouldStartWith "text/csv"
                    reply.headers[HttpHeaders.ContentDisposition].shouldNotBeNull() shouldContain "masroof-vat-2026-Q4.csv"
                    reply.text shouldStartWith
                        "\uFEFFDate,Supplier,Supplier TRN,Invoice,Invoice Kind,Category,Employee,Claim,Net AED,VAT AED,Reclaimed AED,Status,Reasons\r\n"
                    reply.text shouldContain "'=HYPERLINK"
                    reply.text shouldContain ",100.00,5.00,5.00,recoverable,evidence_ok Art. 54(1)(a)"
                }
            }
        }

        "finance decides what the receipt leaves open, and nothing else" {
            TestDatabase.create().use { store ->
                service(store) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee)
                    val invoice = Invoice(InvoiceKind.simplified, "A-77", "100482917300003", aed("5.00"))
                    val phone =
                        spent(
                            karim.id,
                            aed("105.00"),
                            "Sky Telecom",
                            paidWith = PaidWith.own_money,
                            kind = Kind.phone,
                            invoice = invoice,
                            receiptId = receipt(karim.id),
                        )
                    meera.decide(phone.id, VatDecisionWanted.reclaim).problem.code shouldBe ProblemCode.not_found
                    claimed(phone, state = ClaimState.approved)
                    meera
                        .quarter()
                        .sums.review.total shouldBe aed("5.00")

                    meera.decide(phone.id, VatDecisionWanted.reclaim, " ").problem.errors shouldBe
                        listOf(FieldProblem("note", FieldProblemCode.required))
                    val decided = meera.decide(phone.id, VatDecisionWanted.reclaim).body<Expense>()
                    decided.vat.status shouldBe VatStatus.recoverable
                    decided.vat.reclaimed shouldBe aed("5.00")
                    decided.vat.decision
                        .shouldNotBeNull()
                        .by.id shouldBe meera.id
                    decided.version shouldBe 2
                    meera
                        .quarter()
                        .sums.reclaimed.total shouldBe aed("5.00")
                    meera
                        .decide(phone.id, VatDecisionWanted.refuse)
                        .problem.details
                        ?.version shouldBe 2
                    meera
                        .decide(phone.id, VatDecisionWanted.refuse, version = 2)
                        .body<Expense>()
                        .vat.reclaimed shouldBe aed("0")
                    val open = meera.decide(phone.id, VatDecisionWanted.none, "", 3).body<Expense>()
                    open.vat.status shouldBe VatStatus.review
                    open.vat.decision.shouldBeNull()

                    // No invoice, no VAT: that is not a matter of opinion.
                    val lost = spent(karim.id, aed("210.00"), "Paper Shop", paidWith = PaidWith.own_money, kind = Kind.office)
                    claimed(lost, state = ClaimState.approved)
                    meera.decide(lost.id, VatDecisionWanted.reclaim).problem.code shouldBe ProblemCode.wrong_state

                    karim.decide(phone.id, VatDecisionWanted.reclaim, version = 4).problem.code shouldBe ProblemCode.forbidden
                    visitor(Role.finance).decide(phone.id, VatDecisionWanted.reclaim, version = 4).problem.code shouldBe
                        ProblemCode.not_found
                    val shared = spent(colleagueOfAll(), aed("105.00"), "Sky Telecom", kind = Kind.phone, invoice = invoice)
                    claimed(shared, state = ClaimState.approved)
                    meera.decide(shared.id, VatDecisionWanted.reclaim).problem.code shouldBe ProblemCode.demo_shared
                    meera
                        .quarter()
                        .items
                        .single { it.expenseId == shared.id }
                        .demoShared shouldBe true
                }
            }
        }
    })
