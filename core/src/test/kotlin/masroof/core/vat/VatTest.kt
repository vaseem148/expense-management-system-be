package masroof.core.vat

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.Arb
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.datetime.LocalDate
import masroof.core.day
import masroof.core.expense
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Invoice
import masroof.core.invoice
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Money.Companion.aed
import masroof.core.money.Rate
import masroof.core.receipt.InvoiceKind
import masroof.core.vat.VatBasis.judgement
import masroof.core.vat.VatBasis.law

class VatTest :
    StringSpec({
        val dirham = Rate.dirham(day("2026-12-21"))
        val dollar = Rate(3_672_500, day("2026-12-21"))

        fun judge(
            expense: ExpenseFacts,
            decision: VatDecision? = null,
            rate: Rate = dirham,
        ) = Vat.judge(expense, rate, decision)

        /** An expense of 105 dirhams with 5 of VAT and a receipt that has everything. */
        fun bought(
            code: CategoryCode? = CategoryCode.office,
            fils: Long = 10_500,
            vat: Long? = Vat.included(aed(fils)).amount,
            kind: InvoiceKind = InvoiceKind.simplified,
            trn: String = "100291847300003",
            on: String = "2026-12-21",
            cash: Boolean = false,
        ) = expense(code = code, fils = fils, spentOn = on, paidInCash = cash, invoice = invoice("A-1", trn, vat, kind))

        fun VatJudgement.codes() = reasons.map(VatReason::code)

        // ---------------------------------------------------------------- the five percent

        "five percent on top and five percent inside of the total are the same fils, whatever the sum" {
            checkAll(5_000, Arb.long(0L..1_000_000_000L)) { net ->
                val vat = Vat.onTop(aed(net))
                Vat.included(aed(net + vat.amount)) shouldBe vat
            }
            Vat.onTop(aed(9)) shouldBe aed(0)
            Vat.onTop(aed(10)) shouldBe aed(1)
            Vat.included(aed(10_500)) shouldBe aed(500)
        }

        "a tip or the tourism fee of a hotel make the VAT a little less, but it is never more than five percent" {
            Vat.fits(aed(500), aed(10_500)) shouldBe true
            // every line rounded on its own
            Vat.fits(aed(505), aed(10_500)) shouldBe true
            Vat.fits(aed(506), aed(10_500)) shouldBe false
            // five percent of the total instead of the part that is in it: the mistake of a till
            Vat.fits(aed(525), aed(10_500)) shouldBe false
            // 105.00 and a tip of 20 percent
            Vat.fits(aed(500), aed(12_600)) shouldBe true
            Vat.fits(aed(500), aed(20_000)) shouldBe false
            Vat.fits(aed(0), aed(10_500)) shouldBe false
            Vat.fits(aed(0), aed(3)) shouldBe false
        }

        // ---------------------------------------------------------------- the five answers

        "a tax invoice with everything can be reclaimed, and the article is the one of its kind" {
            judge(bought()) shouldBe
                VatJudgement(
                    VatStatus.recoverable,
                    aed(500),
                    aed(500),
                    listOf(VatReason(VatReasonCode.evidence_ok, law, "Law 55(1)(a), Reg. 59(2)")),
                )
            judge(bought(kind = InvoiceKind.full)).reasons shouldBe
                listOf(VatReason(VatReasonCode.evidence_ok, law, "Law 55(1)(a), Reg. 59(1)"))
        }

        "a hotel and a meal on a trip are work, by our own reading" {
            for (code in listOf(CategoryCode.hotel, CategoryCode.travel_meal)) {
                val judged = judge(bought(code))
                judged.status shouldBe VatStatus.recoverable
                judged.codes() shouldBe listOf(VatReasonCode.evidence_ok, VatReasonCode.travel_need)
                judged.reasons.last().basis shouldBe judgement
                judged.mayBeDecided shouldBe true
            }
        }

        "the law keeps the VAT on guests and on gifts for the team, however good the invoice is" {
            val meal = judge(bought(CategoryCode.client_meal))
            meal shouldBe
                VatJudgement(
                    VatStatus.blocked,
                    aed(500),
                    aed(0),
                    listOf(VatReason(VatReasonCode.entertainment, law, "Reg. 53(1)(a)")),
                )
            meal.mayBeDecided shouldBe false
            judge(bought(CategoryCode.team_event)).codes() shouldBe listOf(VatReasonCode.staff_benefit)
        }

        "taxis, flights, fees and fines carry no VAT" {
            fun plain(code: CategoryCode) = judge(expense(code = code))
            plain(CategoryCode.taxi).reasons shouldBe listOf(VatReason(VatReasonCode.exempt_transport, law, "Law 46(4), Reg. 45"))
            plain(CategoryCode.flight).reasons shouldBe listOf(VatReason(VatReasonCode.zero_rated, law, "Law 45(2)"))
            plain(CategoryCode.government_fee).reasons shouldBe listOf(VatReason(VatReasonCode.outside_scope, law, "Law 10(1)"))
            plain(CategoryCode.fine).reasons shouldBe listOf(VatReason(VatReasonCode.outside_scope, judgement, null))
            for (code in listOf(CategoryCode.taxi, CategoryCode.flight, CategoryCode.government_fee, CategoryCode.fine)) {
                plain(code).status shouldBe VatStatus.no_vat
                plain(code).mayBeDecided shouldBe false
            }
        }

        "VAT on a taxi, printed by a registered company: a person has to look, and may reclaim it" {
            val ride = bought(CategoryCode.taxi)
            judge(ride).status shouldBe VatStatus.review
            judge(ride).reasons.single().basis shouldBe judgement
            judge(ride, VatDecision.reclaim).reclaimed shouldBe aed(500)
            // without a TRN nobody can reclaim it anyway
            judge(bought(CategoryCode.taxi, trn = "")).status shouldBe VatStatus.no_vat
        }

        "what is often partly private waits for finance" {
            for (code in listOf(CategoryCode.fuel_parking, CategoryCode.phone, CategoryCode.other, null)) {
                val judged = judge(bought(code))
                judged.status shouldBe VatStatus.review
                judged.codes() shouldBe listOf(VatReasonCode.mixed_use, VatReasonCode.evidence_ok)
                judged.reclaimed shouldBe aed(0)
                judged.onReceipt shouldBe aed(500)
            }
        }

        // ---------------------------------------------------------------- evidence

        "everything that is missing is named, each with its article" {
            judge(bought(trn = "")).reasons shouldBe listOf(VatReason(VatReasonCode.trn_missing, law, "Reg. 59(2)(b)"))
            judge(bought(trn = "12345")).reasons shouldBe listOf(VatReason(VatReasonCode.trn_wrong, law, "Reg. 59(2)(b)"))
            judge(bought(vat = null)).reasons shouldBe listOf(VatReason(VatReasonCode.vat_not_shown, law, "Reg. 59(2)(e)"))
            judge(bought(trn = "", vat = null, kind = InvoiceKind.full)).reasons shouldBe
                listOf(
                    VatReason(VatReasonCode.trn_missing, law, "Reg. 59(1)(b)"),
                    VatReason(VatReasonCode.vat_not_shown, law, "Reg. 59(1)(k)"),
                )
            judge(bought(trn = "", vat = null, kind = InvoiceKind.none)).codes() shouldBe
                listOf(VatReasonCode.not_a_tax_invoice, VatReasonCode.trn_missing, VatReasonCode.vat_not_shown)
        }

        "without a receipt there is one reason, not a list of what the paper would have to show" {
            val judged = judge(expense(code = CategoryCode.office, receipt = null, invoice = Invoice.none))
            judged.status shouldBe VatStatus.evidence_missing
            judged.reasons shouldBe listOf(VatReason(VatReasonCode.not_a_tax_invoice, law, "Law 55(1)(a)"))
        }

        "VAT that does not add up says what it should be" {
            val judged = judge(bought(vat = 1_250))
            judged.status shouldBe VatStatus.evidence_missing
            judged.reasons shouldBe
                listOf(VatReason(VatReasonCode.vat_sum_wrong, law, "Law 3, Reg. 61", expected = aed(500), found = aed(1_250)))
            judged.onReceipt shouldBe aed(1_250)
            judged.reclaimed shouldBe aed(0)
        }

        "ten thousand dirhams are still enough for a simplified invoice, one fils more is not" {
            judge(bought(fils = 1_000_000)).status shouldBe VatStatus.recoverable
            val judged = judge(bought(fils = 1_000_001))
            judged.status shouldBe VatStatus.evidence_missing
            judged.reasons shouldBe
                listOf(VatReason(VatReasonCode.full_invoice_needed, law, "Reg. 59(5)(b)", limit = aed(1_000_000)))
        }

        "above ten thousand a full invoice has to name the company, and somebody has to look" {
            judge(bought(fils = 1_000_000, kind = InvoiceKind.full)).status shouldBe VatStatus.recoverable
            val judged = judge(bought(fils = 1_000_001, kind = InvoiceKind.full))
            judged.status shouldBe VatStatus.review
            judged.codes() shouldBe listOf(VatReasonCode.recipient_unchecked, VatReasonCode.evidence_ok)
            judge(bought(fils = 1_000_001, kind = InvoiceKind.full), VatDecision.reclaim).status shouldBe VatStatus.recoverable
        }

        "cash above a hundred thousand: from the first of January 2027 on, and it is the value without the VAT that counts" {
            fun paid(
                on: String,
                fils: Long,
                cash: Boolean = true,
            ) = judge(bought(CategoryCode.equipment, fils, kind = InvoiceKind.full, on = on, cash = cash))
            // 105,000 with VAT are worth 100,000: not above the limit
            paid("2027-01-01", 10_500_000).codes() shouldBe listOf(VatReasonCode.recipient_unchecked, VatReasonCode.evidence_ok)
            val above = paid("2027-01-01", 10_500_100)
            above.status shouldBe VatStatus.blocked
            above.reasons shouldBe
                listOf(VatReason(VatReasonCode.cash_above_limit, law, "Reg. 54(3), Min. Dec. 256/2026", limit = aed(10_000_000)))
            above.mayBeDecided shouldBe false
            paid("2026-12-31", 10_500_100).status shouldBe VatStatus.review
            paid("2027-01-01", 10_500_100, cash = false).status shouldBe VatStatus.review
        }

        // ---------------------------------------------------------------- other countries

        "a supplier from abroad charges no VAT of the UAE, also when its own tax is on the bill" {
            fun abroad(
                code: CategoryCode,
                invoice: Invoice = Invoice.none,
            ) = judge(
                expense(code = code, amount = Money(4_200, Currency.USD), amountAed = aed(15_425), invoice = invoice),
                rate = dollar,
            )
            abroad(CategoryCode.software).reasons shouldBe
                listOf(VatReason(VatReasonCode.foreign_supplier, judgement, "Law 48(1)"))
            abroad(CategoryCode.client_meal).reasons shouldBe listOf(VatReason(VatReasonCode.foreign_supplier, judgement, null))
            abroad(CategoryCode.taxi).codes() shouldBe listOf(VatReasonCode.foreign_supplier)
            val taxed = abroad(CategoryCode.hotel, Invoice(InvoiceKind.full, "7", "GB123456789", Money(700, Currency.USD)))
            taxed.status shouldBe VatStatus.no_vat
            taxed.onReceipt shouldBe aed(2_571)
        }

        "a supplier of the UAE that charges in dollars has to show the VAT in dirhams: finance looks" {
            val bill =
                expense(
                    code = CategoryCode.software,
                    amount = Money(10_500, Currency.USD),
                    amountAed = aed(38_561),
                    invoice = Invoice(InvoiceKind.full, "7", "100291847300003", Money(500, Currency.USD)),
                )
            val judged = judge(bill, rate = dollar)
            judged.status shouldBe VatStatus.review
            judged.codes() shouldBe listOf(VatReasonCode.vat_not_shown, VatReasonCode.evidence_ok)
            judged.onReceipt shouldBe aed(1_836)
            judge(bill, VatDecision.reclaim, dollar).reclaimed shouldBe aed(1_836)
        }

        // ---------------------------------------------------------------- the decision of a person

        "finance decides where a judgement stands, both ways, and can change its mind" {
            val parking = bought(CategoryCode.fuel_parking)
            val given = judge(parking, VatDecision.reclaim)
            given.status shouldBe VatStatus.recoverable
            given.reclaimed shouldBe aed(500)
            given.codes().first() shouldBe VatReasonCode.decided
            given.mayBeDecided shouldBe true
            val hotel = judge(bought(CategoryCode.hotel), VatDecision.refuse)
            hotel.status shouldBe VatStatus.blocked
            hotel.reclaimed shouldBe aed(0)
            hotel.mayBeDecided shouldBe true
        }

        "a decision never wins against the law or against missing evidence" {
            for (expense in listOf(bought(CategoryCode.client_meal), bought(trn = ""), expense(code = CategoryCode.taxi))) {
                judge(expense, VatDecision.reclaim) shouldBe judge(expense)
            }
        }

        // ---------------------------------------------------------------- whatever comes

        val anything =
            arbitrary { source ->
                val random = source.random
                val foreign = random.nextInt(4) == 0
                val currency = if (foreign) Currency.USD else Currency.AED
                val total = random.nextLong(1, 12_000_000)
                val vat = if (random.nextInt(4) == 0) null else random.nextLong(0, total + 1)
                expense(
                    code = (CategoryCode.entries + null)[random.nextInt(CategoryCode.entries.size + 1)],
                    amount = Money(total, currency),
                    amountAed = if (foreign) dollar.toAed(Money(total, currency)) else aed(total),
                    spentOn = listOf("2026-12-31", "2027-01-01")[random.nextInt(2)],
                    paidInCash = random.nextBoolean(),
                    receipt = if (random.nextInt(5) == 0) null else masroof.core.expense().receipt,
                    invoice =
                        Invoice(
                            InvoiceKind.entries[random.nextInt(3)],
                            "",
                            listOf("", "1", "100291847300003")[random.nextInt(3)],
                            (
                                if (random.nextBoolean()) {
                                    Vat
                                        .included(
                                            Money(total, currency),
                                        ).amount
                                } else {
                                    vat
                                }
                            )?.let { Money(it, currency) },
                        ),
                )
            }

        "whatever comes: never more is reclaimed than the receipt shows, and there is always a reason" {
            checkAll(5_000, anything) { expense ->
                val rate = if (expense.amount.currency == Currency.USD) dollar else dirham
                for (decision in listOf(null, VatDecision.reclaim, VatDecision.refuse)) {
                    val judged = judge(expense, decision, rate)
                    withClue("$expense $decision -> $judged") {
                        judged.reclaimed shouldBeIn listOf(aed(0), judged.onReceipt)
                        if (judged.status != VatStatus.recoverable) judged.reclaimed shouldBe aed(0)
                        judged.onReceipt shouldBeLessThanOrEqualTo expense.amountAed
                        judged.reasons.shouldNotBeEmpty()
                        judged.reasons.size shouldBeLessThanOrEqualTo 8
                        judged.codes().toSet().size shouldBe judged.reasons.size
                        // what stands in the law has an article, and it fits into the contract
                        judged.reasons.filter { it.basis == law }.forEach { it.article shouldNotBe null }
                        judged.reasons.forEach { ((it.article ?: "").length <= 60) shouldBe true }
                        val forbidden = judged.reasons.any { it.basis == law && it.code.forbids }
                        if (forbidden) judged.reclaimed shouldBe aed(0)
                        if (judged.status == VatStatus.recoverable) {
                            Trn.of(expense.invoice.trn) shouldNotBe null
                            judged.codes() shouldContain
                                (if (decision == null) VatReasonCode.evidence_ok else VatReasonCode.decided)
                        }
                    }
                }
            }
        }

        "what the categories say of themselves is what comes out for a good receipt" {
            for (code in CategoryCode.entries) {
                val judged = judge(if (code.vat == VatStatus.no_vat) expense(code = code) else bought(code))
                withClue(code) { judged.status shouldBe code.vat }
            }
        }

        "the day on which the cash rule begins is the one of the decision" {
            Vat.CASH_COUNTS_FROM shouldBe LocalDate(2027, 1, 1)
            listOf(Vat.SIMPLIFIED_UP_TO, Vat.CASH_UP_TO) shouldContainExactly listOf(aed(1_000_000), aed(10_000_000))
        }
    })
