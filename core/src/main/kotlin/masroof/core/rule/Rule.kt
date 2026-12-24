@file:OptIn(ExperimentalSerializationApi::class)

package masroof.core.rule

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import masroof.core.expense.Grade
import masroof.core.money.Currency
import masroof.core.money.Money
import kotlin.uuid.Uuid

/** The rules that an administrator can change. */
enum class RuleCode {
    over_limit,
    receipt_missing,
    category_blocked,
    closed_day,
    too_old,
    duplicate_receipt,
    paid_by_card,
    split_purchase,
    unusual_amount,
    ;

    /** The code of the findings that this rule makes. */
    val finding: FindingCode get() = FindingCode.valueOf(name)
}

/** `grade` null: for all grades that have no limit of their own. */
@Serializable
data class CategoryLimit(
    val categoryId: Uuid,
    val grade: Grade?,
    val per: LimitPer,
    val limit: Money,
)

/** The settings of all rules in one shape, as in the contract; each rule has its own few. `RuleSettings.problems` says what is wrong with them. */
@Serializable
data class RuleSettings(
    @EncodeDefault(NEVER) val limits: List<CategoryLimit>? = null,
    @EncodeDefault(NEVER) val above: Money? = null,
    @EncodeDefault(NEVER) val categoryIds: List<Uuid>? = null,
    @EncodeDefault(NEVER) val weekend: Boolean? = null,
    @EncodeDefault(NEVER) val holidays: Boolean? = null,
    @EncodeDefault(NEVER) val days: Int? = null,
    @EncodeDefault(NEVER) val strictness: Int? = null,
    @EncodeDefault(NEVER) val minCount: Int? = null,
) {
    /**
     * What is wrong with these settings for this rule: one that is missing, one that belongs to another rule, a category that does not
     * exist, a limit that is not in dirhams, the same limit twice. Empty when they can be saved. (Ranges are in the contract.)
     */
    fun problems(
        code: RuleCode,
        categoryIds: Set<Uuid>,
    ): List<SettingProblem> {
        val given =
            mapOf(
                "limits" to limits,
                "above" to above,
                "categoryIds" to this.categoryIds,
                "weekend" to weekend,
                "holidays" to holidays,
                "days" to days,
                "strictness" to strictness,
                "minCount" to minCount,
            ).filterValues { it != null }.keys
        val wanted = belonging.getValue(code)
        return buildList {
            (wanted - given).forEach { add(SettingProblem("settings.$it", "required")) }
            (given - wanted).forEach { add(SettingProblem("settings.$it", "not_allowed")) }
            if (above != null && above.currency != Currency.AED) add(SettingProblem("settings.above.currency", "not_allowed"))
            this@RuleSettings.categoryIds?.forEachIndexed { index, id ->
                if (id !in categoryIds) add(SettingProblem("settings.categoryIds[$index]", "does_not_exist"))
            }
            val seen = mutableSetOf<Triple<Uuid, Grade?, LimitPer>>()
            limits?.forEachIndexed { index, line ->
                if (line.categoryId !in categoryIds) add(SettingProblem("settings.limits[$index].categoryId", "does_not_exist"))
                if (line.limit.currency !=
                    Currency.AED
                ) {
                    add(SettingProblem("settings.limits[$index].limit.currency", "not_allowed"))
                }
                if (!seen.add(
                        Triple(line.categoryId, line.grade, line.per),
                    )
                ) {
                    add(SettingProblem("settings.limits[$index]", "not_allowed"))
                }
            }
        }
    }

    companion object {
        /** Which settings each rule has: exactly these, all of them. */
        val belonging: Map<RuleCode, Set<String>> =
            mapOf(
                RuleCode.over_limit to setOf("limits"),
                RuleCode.receipt_missing to setOf("above"),
                RuleCode.category_blocked to setOf("categoryIds"),
                RuleCode.closed_day to setOf("weekend", "holidays", "categoryIds"),
                RuleCode.too_old to setOf("days"),
                RuleCode.duplicate_receipt to setOf("days"),
                RuleCode.paid_by_card to setOf("days"),
                RuleCode.split_purchase to setOf("days"),
                RuleCode.unusual_amount to setOf("strictness", "minCount"),
            )
    }
}

/** A field of the settings and a code of the contract's `FieldProblem`. */
data class SettingProblem(
    val field: String,
    val code: String,
)

data class Rule(
    val code: RuleCode,
    val active: Boolean,
    val severity: Severity,
    val settings: RuleSettings,
)
