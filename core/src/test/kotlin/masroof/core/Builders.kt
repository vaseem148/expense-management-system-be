package masroof.core

import kotlinx.datetime.LocalDate
import masroof.core.calendar.Dubai
import masroof.core.calendar.UaeHolidays
import masroof.core.claim.ClaimState
import masroof.core.expense.Category
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Grade
import masroof.core.expense.InClaim
import masroof.core.expense.Invoice
import masroof.core.expense.PaidWith
import masroof.core.expense.PictureHash
import masroof.core.expense.ReceiptFacts
import masroof.core.money.Money
import masroof.core.money.Money.Companion.aed
import masroof.core.receipt.InvoiceKind
import masroof.core.rule.CardPaymentFacts
import masroof.core.rule.CategoryLimit
import masroof.core.rule.LimitPer
import masroof.core.rule.Rule
import masroof.core.rule.RuleBook
import masroof.core.rule.RuleCode
import masroof.core.rule.RuleSettings
import masroof.core.rule.Severity
import masroof.core.rule.Spender
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

/** Ids that are the same in every run and can be read in a failure: number 7 ends with ...0007. */
fun id(number: Int): Uuid = Uuid.parse("01a2a7ec-2200-7000-8000-" + number.toString().padStart(12, '0'))

fun day(text: String): LocalDate = LocalDate.parse(text)

val categories: Map<CategoryCode, Category> = CategoryCode.entries.associateWith { Category(id(301 + it.ordinal), it) }

fun category(code: CategoryCode): Category = categories.getValue(code)

val priya = Spender(id(102), Grade.consultant)
val mei = Spender(id(108), Grade.associate)

/** An expense in which everything is in order: a taxi on a Monday, paid with own money. Each one is written down a minute after the one before. */
fun expense(
    number: Int = 1,
    owner: Spender = priya,
    merchant: String = "City Hop Taxi",
    spentOn: String = "2026-12-21",
    fils: Long = 3_850,
    amount: Money = aed(fils),
    amountAed: Money = aed(fils),
    code: CategoryCode? = CategoryCode.taxi,
    purpose: String = "To the client and back",
    paidWith: PaidWith = PaidWith.own_money,
    paidInCash: Boolean = false,
    units: Int = 1,
    attendees: String = if (code == CategoryCode.client_meal) "Omar Haddad and two guests" else "",
    invoice: Invoice = Invoice.none,
    justification: String = "",
    receipt: ReceiptFacts? = ReceiptFacts(id(600 + number), fileHash = "file-$number"),
    claim: InClaim? = null,
    transactionId: Uuid? = null,
): ExpenseFacts =
    ExpenseFacts(
        id = id(number),
        ownerId = owner.id,
        merchant = merchant,
        spentOn = day(spentOn),
        amount = amount,
        amountAed = amountAed,
        category = code?.let(::category),
        capturedAt = Dubai.startOf(day(spentOn)) + 20.hours + number.minutes,
        purpose = purpose,
        paidWith = paidWith,
        paidInCash = paidInCash,
        units = units,
        attendees = attendees,
        invoice = invoice,
        justification = justification,
        receipt = receipt,
        claim = claim,
        transactionId = transactionId,
    )

fun handedIn(
    on: String,
    number: String = "C-2026-00399",
    state: ClaimState = ClaimState.submitted,
): InClaim = InClaim(id(500), number, state, Dubai.startOf(day(on)) + 9.hours)

fun invoice(
    number: String = "",
    trn: String = "100291847300003",
    vat: Long? = null,
    kind: InvoiceKind = InvoiceKind.simplified,
): Invoice = Invoice(kind, number, trn, vat?.let(::aed))

fun picture(hex: String): ReceiptFacts = ReceiptFacts(id(699), fileHash = null, pictureHash = PictureHash(hex))

fun payment(
    number: Int = 801,
    merchant: String = "CITY HOP TAXI DUBAI",
    on: String = "2026-12-21",
    fils: Long = 3_850,
    amount: Money = aed(fils),
    billed: Money = aed(fils),
    holder: Spender = priya,
    expenseId: Uuid? = null,
    isPrivate: Boolean = false,
): CardPaymentFacts = CardPaymentFacts(id(number), holder.id, merchant, day(on), amount, billed, expenseId, isPrivate)

private fun limit(
    code: CategoryCode,
    per: LimitPer,
    dirhams: Long,
    grade: Grade? = null,
) = CategoryLimit(category(code).id, grade, per, aed(dirhams * 100))

/** The rules as the company has them, the same as in the reference data of the database. */
val companyRules: List<Rule> =
    listOf(
        Rule(
            RuleCode.over_limit,
            true,
            Severity.warn,
            RuleSettings(
                limits =
                    listOf(
                        limit(CategoryCode.hotel, LimitPer.night, 800),
                        limit(CategoryCode.hotel, LimitPer.night, 1_100, Grade.principal),
                        limit(CategoryCode.hotel, LimitPer.night, 1_600, Grade.partner),
                        limit(CategoryCode.client_meal, LimitPer.person, 120),
                        limit(CategoryCode.travel_meal, LimitPer.day, 200),
                        limit(CategoryCode.taxi, LimitPer.day, 250),
                        limit(CategoryCode.equipment, LimitPer.expense, 6_000),
                    ),
            ),
        ),
        Rule(RuleCode.receipt_missing, true, Severity.stop, RuleSettings(above = aed(5_000))),
        Rule(RuleCode.category_blocked, true, Severity.stop, RuleSettings(categoryIds = listOf(category(CategoryCode.fine).id))),
        Rule(
            RuleCode.closed_day,
            true,
            Severity.inform,
            RuleSettings(
                weekend = true,
                holidays = true,
                categoryIds = listOf(category(CategoryCode.hotel).id, category(CategoryCode.flight).id),
            ),
        ),
        Rule(RuleCode.too_old, true, Severity.warn, RuleSettings(days = 60)),
        Rule(RuleCode.duplicate_receipt, true, Severity.stop, RuleSettings(days = 180)),
        Rule(RuleCode.paid_by_card, true, Severity.stop, RuleSettings(days = 4)),
        Rule(RuleCode.split_purchase, true, Severity.warn, RuleSettings(days = 2)),
        Rule(RuleCode.unusual_amount, true, Severity.inform, RuleSettings(strictness = 35, minCount = 8)),
    )

val companyRuleBook = RuleBook(companyRules, UaeHolidays.calendar)
