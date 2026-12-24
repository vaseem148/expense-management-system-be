package masroof.service.api

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.EncodeDefault.Mode.NEVER
import kotlinx.serialization.Serializable
import masroof.core.LocalText
import masroof.core.expense.Role
import masroof.core.money.Money
import kotlin.time.Instant

enum class Client { web, native }

enum class Permission {
    approve,
    see_team,
    see_company,
    pay,
    decide_vat,
    set_budgets,
    see_people,
    change_people,
    change_rules,
    see_activity,
}

@Serializable
data class DemoSignIn(
    val role: Role,
    val client: Client,
)

@Serializable
data class SignIn(
    val email: String,
    val password: String,
    val client: Client,
) {
    override fun toString(): String = "SignIn(client=$client)"
}

/** A browser sends the token as a cookie and leaves the field out. */
@Serializable
data class RefreshRequest(
    @EncodeDefault(NEVER) val refreshToken: String? = null,
) {
    override fun toString(): String = "RefreshRequest"
}

@Serializable
data class PasswordChange(
    val current: String,
    val next: String,
) {
    override fun toString(): String = "PasswordChange"
}

@Serializable
data class CompanyInfo(
    val name: LocalText,
    val trn: String,
    val financeAbove: Money,
)

@Serializable
data class DemoInfo(
    val endsAt: Instant,
)

@Serializable
data class Me(
    val person: Person,
    val can: List<Permission>,
    val company: CompanyInfo,
    val demo: DemoInfo?,
)

@Serializable
data class Session(
    val accessToken: String,
    val expiresIn: Int,
    val refreshToken: String?,
    val me: Me,
) {
    override fun toString(): String = "Session(person=${me.person.id})"
}
