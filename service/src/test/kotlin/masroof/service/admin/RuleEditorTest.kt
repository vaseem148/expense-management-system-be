package masroof.service.admin

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.core.rule.CategoryLimit
import masroof.core.rule.FindingCode
import masroof.core.rule.LimitPer
import masroof.core.rule.RuleCode
import masroof.core.rule.RuleSettings
import masroof.core.rule.Severity
import masroof.service.Kind
import masroof.service.Reply
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.ProblemCode
import masroof.service.api.RuleList
import masroof.service.api.RuleUpdate
import masroof.service.api.RuleView
import masroof.service.emptyWorlds
import masroof.service.expense
import masroof.service.service
import masroof.service.spent
import masroof.service.usd
import kotlin.uuid.Uuid

private suspend fun Visitor.rule(code: RuleCode): RuleView = get("/rules").body<RuleList>().items.single { it.code == code }

private suspend fun Visitor.change(
    rule: RuleView,
    settings: RuleSettings = rule.settings,
    active: Boolean = rule.active,
    severity: Severity = rule.severity,
    version: Int = rule.version,
): Reply = put("/rules/${rule.code}", RuleUpdate(active, severity, settings, version))

class RuleEditorTest :
    StringSpec({
        "everybody reads the rules, an administrator changes them for the own world" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val karim = tomas.colleague(Role.employee)
                    karim
                        .get("/rules")
                        .body<RuleList>()
                        .items
                        .map { it.code } shouldContainExactly RuleCode.entries
                    val before = tomas.rule(RuleCode.receipt_missing)
                    before.updatedBy.shouldBeNull()

                    val after =
                        tomas
                            .change(
                                before,
                                RuleSettings(above = aed("10.00")),
                                severity = Severity.stop,
                            ).body<RuleView>()
                    after.version shouldBe before.version + 1
                    after.settings.above shouldBe aed("10.00")
                    after.updatedBy.shouldNotBeNull().id shouldBe tomas.id
                    karim.rule(RuleCode.receipt_missing) shouldBe after
                    tomas
                        .change(before)
                        .problem.details
                        ?.version shouldBe after.version

                    visitor(Role.admin).rule(RuleCode.receipt_missing) shouldBe before
                    for (role in listOf(Role.employee, Role.manager, Role.finance)) {
                        tomas
                            .colleague(role)
                            .change(after)
                            .problem.code shouldBe ProblemCode.forbidden
                    }
                    nobody.get("/rules").problem.code shouldBe ProblemCode.signed_out
                    tomas.put("/rules/no_such_rule", RuleUpdate(true, Severity.warn, RuleSettings(), 1)).problem.code shouldBe
                        ProblemCode.invalid
                }
            }
        }

        "a changed rule speaks at once about what is still open" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val karim = tomas.colleague(Role.employee)
                    val lunch = spent(karim.id, aed("40.00"), paidWith = PaidWith.own_money)

                    suspend fun findings() = expense(lunch.id).findings.map { it.code }
                    val rule = tomas.rule(RuleCode.receipt_missing)
                    tomas.change(rule, RuleSettings(above = aed("500.00"))).status shouldBe 200
                    findings() shouldNotContain FindingCode.receipt_missing
                    tomas.change(rule, RuleSettings(above = aed("20.00")), version = rule.version + 1).status shouldBe 200
                    findings() shouldContain FindingCode.receipt_missing
                    tomas.change(rule, active = false, version = rule.version + 2).status shouldBe 200
                    findings() shouldNotContain FindingCode.receipt_missing
                }
            }
        }

        "settings are those of the rule, all of them and no others" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)

                    suspend fun problems(
                        code: RuleCode,
                        settings: RuleSettings,
                    ) = tomas.change(tomas.rule(code), settings).problem.errors
                    problems(RuleCode.too_old, RuleSettings()) shouldBe
                        listOf(FieldProblem("settings.days", FieldProblemCode.required))
                    problems(RuleCode.too_old, RuleSettings(days = 30, weekend = true)) shouldBe
                        listOf(FieldProblem("settings.weekend", FieldProblemCode.not_allowed))
                    problems(RuleCode.too_old, RuleSettings(days = 0)) shouldBe
                        listOf(FieldProblem("settings.days", FieldProblemCode.too_small, 1))
                    problems(RuleCode.receipt_missing, RuleSettings(above = usd("5.00"))) shouldBe
                        listOf(FieldProblem("settings.above.currency", FieldProblemCode.not_allowed))
                    problems(RuleCode.receipt_missing, RuleSettings(above = aed("1000000.01"))) shouldBe
                        listOf(FieldProblem("settings.above.amount", FieldProblemCode.too_large, 100_000_000))
                    problems(RuleCode.category_blocked, RuleSettings(categoryIds = listOf(Uuid.random()))) shouldBe
                        listOf(FieldProblem("settings.categoryIds[0]", FieldProblemCode.does_not_exist))
                    val limit = CategoryLimit(Kind.hotel.id, null, LimitPer.night, aed("700.00"))
                    problems(RuleCode.over_limit, RuleSettings(limits = listOf(limit, limit))) shouldBe
                        listOf(FieldProblem("settings.limits[1]", FieldProblemCode.not_allowed))
                    tomas.change(tomas.rule(RuleCode.over_limit), RuleSettings(limits = listOf(limit))).status shouldBe 200
                    tomas.change(tomas.rule(RuleCode.category_blocked), RuleSettings(categoryIds = emptyList())).status shouldBe
                        200
                }
            }
        }

        "two administrators at the same moment: one of them reads it again" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val rule = tomas.rule(RuleCode.too_old)
                    val replies =
                        coroutineScope {
                            listOf(30, 60).map { async { tomas.change(rule, RuleSettings(days = it)) } }.awaitAll()
                        }
                    replies.map { it.status } shouldContainExactlyInAnyOrder listOf(200, 409)
                }
            }
        }
    })
