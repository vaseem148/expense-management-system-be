package masroof.service.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.Serializable
import masroof.core.LocalText
import masroof.core.claim.ClaimState
import masroof.core.money.Currency
import masroof.core.money.Money
import kotlin.uuid.Uuid

/*
 * The schemas of openapi.yaml as classes, one file for each part of the contract. They have the names of the contract, except where
 * the engine has a class of that name with a meaning of its own (CategoryInfo, RuleView, VatView). Where the engine's class is
 * the schema it is used here: Money, LocalText, Finding, Invoice, RuleSettings, Forecast, MatchReason.
 */

@Serializable
data class PersonRef(
    val id: Uuid,
    val name: LocalText,
    val departmentId: Uuid,
)

@Serializable
data class Tally(
    val count: Int,
    val total: Money,
) {
    companion object {
        val nothing = Tally(0, Money.zero())
    }
}

/** One page of a list. Lists that carry a sum on top have a class of their own. */
@Serializable
data class Page<T>(
    val items: List<T>,
    val page: Int,
    val limit: Int,
    val total: Int,
)

/** Money that somebody typed: the same shape as [Money], but more than zero, which the contract checks. */
typealias MoneyInput = Money

enum class ProblemCode {
    bad_request,
    signed_out,
    wrong_credentials,
    forbidden,
    demo_shared,
    not_found,
    stale,
    wrong_state,
    own_claim,
    already_claimed,
    already_matched,
    receipt_in_use,
    stopped_by_rules,
    justification_needed,
    empty_claim,
    iban_missing,
    email_taken,
    manager_needed,
    last_admin,
    demo_off,
    too_large,
    wrong_media,
    invalid,
    unreadable_file,
    key_reused,
    too_many_requests,
    internal,
    database_down,
}

enum class FieldProblemCode {
    required,
    unknown,
    wrong_type,
    format,
    too_small,
    too_large,
    too_short,
    too_long,
    too_many,
    not_allowed,
    in_future,
    does_not_exist,
}

@Serializable
data class FieldProblem(
    /** The way to the value, such as `invoice.vat.amount` or `expenseIds[2]`. */
    val field: String,
    val code: FieldProblemCode,
    @EncodeDefault(NEVER) val limit: Long? = null,
)

@Serializable
data class ProblemDetails(
    @EncodeDefault(NEVER) val version: Int? = null,
    @EncodeDefault(NEVER) val state: String? = null,
    @EncodeDefault(NEVER) val expenseIds: List<Uuid>? = null,
    @EncodeDefault(NEVER) val personIds: List<Uuid>? = null,
    @EncodeDefault(NEVER) val count: Int? = null,
    @EncodeDefault(NEVER) val limit: Long? = null,
    @EncodeDefault(NEVER) val seconds: Int? = null,
)

/** RFC 9457. */
@Serializable
data class Problem(
    val type: String,
    val title: String,
    val status: Int,
    val code: ProblemCode,
    @EncodeDefault(NEVER) val errors: List<FieldProblem>? = null,
    @EncodeDefault(NEVER) val details: ProblemDetails? = null,
    @EncodeDefault(NEVER) val requestId: String? = null,
)

@Serializable
data class ClaimRef(
    val id: Uuid,
    val number: String?,
    val title: String,
    val state: ClaimState,
)

@Serializable
data class CategoryTotal(
    val categoryId: Uuid?,
    val total: Money,
)

fun Long.fils(): Money = Money(this, Currency.AED)
