package masroof.core.rule

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import masroof.core.calendar.UaeHolidays
import masroof.core.category
import masroof.core.companyRuleBook
import masroof.core.companyRules
import masroof.core.day
import masroof.core.expense
import masroof.core.expense.CategoryCode
import masroof.core.expense.ExpenseFacts
import masroof.core.expense.Grade
import masroof.core.handedIn
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Money.Companion.aed
import masroof.core.priya

private val today = day("2026-12-24")

internal fun findings(
    expense: ExpenseFacts,
    elsewhere: Elsewhere = Elsewhere.nothing,
    spender: Spender = priya,
    book: RuleBook = companyRuleBook,
): List<Finding> = book.check(listOf(expense), spender, today, elsewhere).getValue(expense.id)

internal fun details(
    code: FindingCode,
    expense: ExpenseFacts,
    elsewhere: Elsewhere = Elsewhere.nothing,
    spender: Spender = priya,
): FindingDetails? = findings(expense, elsewhere, spender).firstOrNull { it.code == code }?.details

class SimpleRulesTest :
    StringSpec({
        "an expense in which everything is right has no findings" {
            findings(expense()).shouldBeEmpty()
        }

        "what is missing in the form is named, all of it" {
            val empty = expense(merchant = " ", code = null, purpose = "", receipt = null, fils = 100)
            findings(empty) shouldContainExactly
                listOf(
                    Finding(
                        FindingCode.incomplete,
                        Severity.stop,
                        FindingDetails(fields = listOf(MissingField.merchant, MissingField.category, MissingField.purpose)),
                    ),
                )
        }

        "a meal with clients needs the names and more than one person, a hotel does not" {
            val meal = expense(code = CategoryCode.client_meal, attendees = "", units = 1, fils = 9_000)
            details(FindingCode.incomplete, meal)?.fields shouldBe listOf(MissingField.attendees, MissingField.units)
            details(FindingCode.incomplete, meal.copy(attendees = "Omar Haddad", units = 2)) shouldBe null
            details(FindingCode.incomplete, expense(code = CategoryCode.hotel, units = 1)) shouldBe null
        }

        "a receipt is needed above fifty dirhams, not at fifty" {
            findings(expense(fils = 5_000, receipt = null)).shouldBeEmpty()
            findings(expense(fils = 5_001, receipt = null)) shouldContainExactly
                listOf(
                    Finding(FindingCode.receipt_missing, Severity.stop, FindingDetails(amount = aed(5_001), limit = aed(5_000))),
                )
            // what counts are the dirhams: 20 dollars are 73.45
            val dollars = expense(amount = Money(2_000, Currency.USD), amountAed = aed(7_345), receipt = null)
            details(FindingCode.receipt_missing, dollars)?.amount shouldBe aed(7_345)
        }

        "the company does not pay fines" {
            findings(expense(code = CategoryCode.fine, merchant = "Dubai Police", fils = 20_000)) shouldContainExactly
                listOf(
                    Finding(
                        FindingCode.category_blocked,
                        Severity.stop,
                        FindingDetails(categoryId = category(CategoryCode.fine).id),
                    ),
                )
        }

        "a weekend has its weekday, a holiday its name, and a holiday on a weekend is a holiday" {
            details(FindingCode.closed_day, expense(spentOn = "2026-12-19")) shouldBe
                FindingDetails(day = day("2026-12-19"), weekday = 6)
            details(FindingCode.closed_day, expense(spentOn = "2026-12-20"))?.weekday shouldBe 7
            details(FindingCode.closed_day, expense(spentOn = "2026-12-18")) shouldBe null
            details(FindingCode.closed_day, expense(spentOn = "2026-12-02")) shouldBe
                FindingDetails(day = day("2026-12-02"), holiday = UaeHolidays.calendar.on(day("2026-12-02"))!!.name)
            details(FindingCode.closed_day, expense(spentOn = "2026-03-21"))?.holiday?.en shouldBe "Eid Al Fitr"
            findings(expense(spentOn = "2026-12-19", code = CategoryCode.hotel, fils = 50_000)).shouldBeEmpty()
        }

        "sixty days are fine, sixty-one are not" {
            details(FindingCode.too_old, expense(spentOn = "2026-10-25")) shouldBe null
            details(FindingCode.too_old, expense(spentOn = "2026-10-24")) shouldBe
                FindingDetails(day = day("2026-10-24"), days = 61, maxDays = 60)
        }

        "a claim does not grow too old while it waits for the manager" {
            val inTime = expense(spentOn = "2026-10-26", claim = handedIn("2026-12-01"))
            companyRuleBook
                .check(listOf(inTime), priya, asOf = day("2026-12-01"))
                .getValue(inTime.id)
                .shouldBeEmpty()
        }

        "a rule that is switched off says nothing, and its severity is the one that was set" {
            val noReceipt = expense(fils = 9_000, receipt = null)

            fun with(change: (Rule) -> Rule) =
                RuleBook(companyRules.map { if (it.code == RuleCode.receipt_missing) change(it) else it }, UaeHolidays.calendar)
            findings(noReceipt, book = with { it.copy(active = false) }).shouldBeEmpty()
            findings(noReceipt, book = with { it.copy(severity = Severity.inform) }).single().severity shouldBe Severity.inform
        }

        "what stops comes first" {
            val much = expense(spentOn = "2026-12-19", fils = 40_000, receipt = null, purpose = "")
            findings(much).map { it.code to it.severity } shouldContainExactly
                listOf(
                    FindingCode.receipt_missing to Severity.stop,
                    FindingCode.incomplete to Severity.stop,
                    FindingCode.over_limit to Severity.warn,
                    FindingCode.closed_day to Severity.inform,
                )
        }

        "every expense of a claim has its own answer" {
            val fine = expense(1)
            val wrong =
                expense(2, fils = 9_000, merchant = "Oasis Fuel Station", code = CategoryCode.fuel_parking, receipt = null)
            val answer = companyRuleBook.check(listOf(fine, wrong), priya, today)
            answer.getValue(fine.id).shouldBeEmpty()
            answer.getValue(wrong.id).map(Finding::code) shouldBe listOf(FindingCode.receipt_missing)
            FindingCounts.of(answer.values.flatten()) shouldBe FindingCounts(stop = 1)
        }

        "the limits of the settings: exactly the own ones, categories that exist, dirhams, no line twice" {
            val ids = CategoryCode.entries.map { category(it).id }.toSet()
            companyRules.forEach { rule -> withClue(rule.code) { rule.settings.problems(rule.code, ids).shouldBeEmpty() } }
            RuleSettings().problems(RuleCode.too_old, ids) shouldBe listOf(SettingProblem("settings.days", "required"))
            RuleSettings(days = 3, strictness = 35).problems(RuleCode.too_old, ids) shouldBe
                listOf(SettingProblem("settings.strictness", "not_allowed"))
            RuleSettings(above = Money(5_000, Currency.USD)).problems(RuleCode.receipt_missing, ids) shouldBe
                listOf(SettingProblem("settings.above.currency", "not_allowed"))
            RuleSettings(categoryIds = listOf(masroof.core.id(999))).problems(RuleCode.category_blocked, ids) shouldBe
                listOf(SettingProblem("settings.categoryIds[0]", "does_not_exist"))
            val line = CategoryLimit(category(CategoryCode.hotel).id, Grade.partner, LimitPer.night, aed(100))
            RuleSettings(limits = listOf(line, line.copy(limit = aed(200)))).problems(RuleCode.over_limit, ids) shouldBe
                listOf(SettingProblem("settings.limits[1]", "not_allowed"))
        }
    })
