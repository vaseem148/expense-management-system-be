package masroof.service.system

import io.ktor.http.HttpStatusCode
import masroof.core.calendar.Dubai
import masroof.core.expense.Role
import masroof.core.money.Rates
import masroof.service.AppJson
import masroof.service.AppVersion
import masroof.service.Config
import masroof.service.Part
import masroof.service.api.Health
import masroof.service.api.HealthStatus
import masroof.service.api.PublicConfig
import masroof.service.api.ReadingMode
import masroof.service.db.DemoStateTable
import masroof.service.db.Store
import masroof.service.http.Answer
import masroof.service.http.ok
import masroof.service.money.DailyRates
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.koin.dsl.module
import kotlin.time.Clock

/** The largest file that may be sent, and what it may be. */
const val LARGEST_FILE = 10 * 1024 * 1024
val mediaTypes = listOf("image/jpeg", "image/png", "application/pdf")

/** What the app has to know before and after signing in. */
val systemPart =
    Part(
        module =
            module {
                single<Rates> { DailyRates }
                single { Company(get()) }
                single { ReferenceReader(get(), get(), get()) }
                single { HealthReader(get(), get()) }
            },
        operations = { koin ->
            val config = koin.get<Config>()

            on("getHealth") {
                val health = koin.get<HealthReader>().health()
                // While the database is away nobody should be sent here.
                val status = if (health.status == HealthStatus.degraded) HttpStatusCode.ServiceUnavailable else HttpStatusCode.OK
                Answer.Json(status, AppJson.encodeToString(health))
            }
            on("getConfig") {
                ok(
                    PublicConfig(
                        version = AppVersion,
                        today = Dubai.today(koin.get()),
                        company = koin.get<Company>().info().name,
                        demoRoles = if (config.demo) Role.entries else emptyList(),
                        reading = if (config.anthropicKey == null) ReadingMode.rules else ReadingMode.claude,
                        maxFileBytes = LARGEST_FILE,
                        mediaTypes = mediaTypes,
                    ),
                )
            }
            on("getReference") { ok(koin.get<ReferenceReader>().reference(caller)) }
        },
    )

class HealthReader(
    private val store: Store,
    private val clock: Clock,
) {
    suspend fun health(): Health {
        val status =
            when {
                !store.isUp() -> HealthStatus.degraded
                store.read { DemoStateTable.selectAll().where { DemoStateTable.finishedAt.isNull() }.empty() } -> HealthStatus.ok
                else -> HealthStatus.starting
            }
        return Health(status, AppVersion, clock.now())
    }
}
