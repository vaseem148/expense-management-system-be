package masroof.service.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import masroof.core.LocalText
import masroof.core.expense.CategoryUnit
import masroof.core.expense.Role
import masroof.core.money.Currency
import masroof.core.vat.VatStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid

enum class HealthStatus { ok, starting, degraded }

@Serializable
data class Health(
    val status: HealthStatus,
    val version: String,
    val time: Instant,
)

enum class ReadingMode { claude, rules }

/** What the app has to know before anybody signs in. */
@Serializable
data class PublicConfig(
    val version: String,
    val today: LocalDate,
    val company: LocalText,
    val demoRoles: List<Role>,
    val reading: ReadingMode,
    val maxFileBytes: Int,
    val mediaTypes: List<String>,
)

@Serializable
data class CategoryInfo(
    val id: Uuid,
    val code: String,
    val name: LocalText,
    val icon: String,
    val unit: CategoryUnit,
    val vatStatus: VatStatus,
    val allowed: Boolean,
)

@Serializable
data class DepartmentInfo(
    val id: Uuid,
    val code: String,
    val name: LocalText,
)

@Serializable
data class CurrencyInfo(
    val code: Currency,
    val name: LocalText,
    val decimals: Int,
    val rateMicro: Long,
)

@Serializable
enum class SampleId {
    @SerialName("karak")
    karak,

    @SerialName("client-lunch")
    client_lunch,

    @SerialName("hotel")
    hotel,

    @SerialName("taxi")
    taxi,

    @SerialName("stationery-ar")
    stationery_ar,

    @SerialName("cloud-usd")
    cloud_usd,

    @SerialName("wrong-vat")
    wrong_vat,

    @SerialName("laptop-full")
    laptop_full,
    ;

    /** The name in the contract, in addresses and in the database. */
    val wire: String get() = name.replace('_', '-')

    companion object {
        fun of(wire: String): SampleId? = entries.firstOrNull { it.wire == wire }
    }
}

@Serializable
data class Sample(
    val id: SampleId,
    val title: LocalText,
    val shows: LocalText,
    val mediaType: String,
)

@Serializable
data class HolidayInfo(
    val day: LocalDate,
    val name: LocalText,
)

@Serializable
data class Reference(
    val categories: List<CategoryInfo>,
    val departments: List<DepartmentInfo>,
    val currencies: List<CurrencyInfo>,
    val samples: List<Sample>,
    val holidays: List<HolidayInfo>,
)
