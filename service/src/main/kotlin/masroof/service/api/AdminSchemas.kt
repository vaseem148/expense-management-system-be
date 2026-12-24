package masroof.service.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import masroof.core.LocalText
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.core.rule.RuleCode
import masroof.core.rule.RuleSettings
import masroof.core.rule.Severity
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Serializable
data class RuleView(
    val code: RuleCode,
    val active: Boolean,
    val severity: Severity,
    val settings: RuleSettings,
    val version: Int,
    val updatedAt: Instant,
    val updatedBy: PersonRef?,
)

@Serializable
data class RuleList(
    val items: List<RuleView>,
)

@Serializable
data class RuleUpdate(
    val active: Boolean,
    val severity: Severity,
    val settings: RuleSettings,
    val version: Int,
)

/** What an administrator fills in about a person. */
interface PersonFields {
    val name: LocalText
    val email: String
    val jobTitle: LocalText
    val role: Role
    val grade: Grade
    val departmentId: Uuid
    val managerId: Uuid?
}

@Serializable
data class NewPerson(
    override val name: LocalText,
    override val email: String,
    override val jobTitle: LocalText,
    override val role: Role,
    override val grade: Grade,
    override val departmentId: Uuid,
    override val managerId: Uuid?,
    val iban: String?,
) : PersonFields

@Serializable
data class PersonUpdate(
    override val name: LocalText,
    override val email: String,
    override val jobTitle: LocalText,
    override val role: Role,
    override val grade: Grade,
    override val departmentId: Uuid,
    override val managerId: Uuid?,
    val active: Boolean,
    val version: Int,
    /** Null takes the IBAN away. Not sent it is [UNCHANGED], which can be no IBAN. */
    @EncodeDefault(NEVER) val iban: String? = UNCHANGED,
    /** Who takes over the people of somebody who is switched off or is no manager any more. */
    @EncodeDefault(NEVER) val reportsTo: Uuid? = null,
) : PersonFields {
    companion object {
        const val UNCHANGED = ""
    }
}

@Serializable
data class Person(
    val id: Uuid,
    override val name: LocalText,
    override val email: String,
    override val jobTitle: LocalText,
    override val role: Role,
    override val grade: Grade,
    override val departmentId: Uuid,
    override val managerId: Uuid?,
    val ibanEnd: String?,
    val active: Boolean,
    val editable: Boolean,
    val version: Int,
) : PersonFields

@Serializable
data class CreatedPerson(
    val person: Person,
    /** Shown once and stored only as a hash. Null in the demo, where nobody signs in with a password. */
    val password: String?,
) {
    override fun toString(): String = "CreatedPerson(person=${person.id})"
}

enum class ActivityKind {
    expense_created,
    claim_submitted,
    claim_withdrawn,
    claim_approved,
    claim_sent_back,
    claim_rejected,
    claim_commented,
    payment_created,
    payment_paid,
    payment_cancelled,
    card_paid,
    card_matched,
    card_unmatched,
    card_private,
    repayment_settled,
    vat_decided,
    budget_changed,
    rule_changed,
    person_created,
    person_changed,
}

enum class ActivityGroup { claims, cards, money, settings }

enum class LinkKind { expense, claim, payment, transaction, department, person, rule }

@Serializable
data class Link(
    val kind: LinkKind,
    val id: String,
)

@Serializable
data class Activity(
    val id: Uuid,
    val kind: ActivityKind,
    val at: Instant,
    val by: PersonRef?,
    val about: String,
    val link: Link?,
    val amount: Money?,
)
