package masroof.service

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopping
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import masroof.service.account.accountPart
import masroof.service.admin.adminPart
import masroof.service.budget.budgetPart
import masroof.service.card.cardPart
import masroof.service.claim.claimPart
import masroof.service.contract.Contract
import masroof.service.db.Store
import masroof.service.demo.demoPart
import masroof.service.expense.expensePart
import masroof.service.home.homePart
import masroof.service.http.Ground
import masroof.service.http.Idempotency
import masroof.service.http.KnownAnswers
import masroof.service.http.Limits
import masroof.service.http.Operations
import masroof.service.http.Rush
import masroof.service.http.docs
import masroof.service.http.installAnswers
import masroof.service.http.serve
import masroof.service.jobs.Jobs
import masroof.service.payment.paymentPart
import masroof.service.receipt.receiptPart
import masroof.service.session.sessionPart
import masroof.service.system.systemPart
import masroof.service.vat.vatPart
import org.koin.core.Koin
import org.koin.core.module.Module
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.slf4j.LoggerFactory
import java.util.Properties
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** One JSON for the whole program. A field that the contract does not know is an error, not something to ignore. */
val AppJson: Json =
    Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = false
    }

val AppVersion: String by lazy {
    val properties = Properties()
    Store::class.java.getResourceAsStream("/version.properties").use { properties.load(it) }
    properties.getProperty("version")
}

/** The parts of the service. Each has a file of its own that says what is in it. */
private val parts: List<Part> =
    listOf(
        systemPart,
        sessionPart,
        accountPart,
        expensePart,
        claimPart,
        paymentPart,
        homePart,
        cardPart,
        budgetPart,
        vatPart,
        adminPart,
        receiptPart,
        demoPart,
    )

/**
 * Puts the application together. Tests call it with their own database, clock and settings, without the work in the background, and
 * with [replacements] for what they do not want to have for real.
 */
fun Application.masroof(
    config: Config,
    store: Store,
    clock: Clock = Clock.System,
    background: Boolean = true,
    replacements: Module = module {},
): Koin {
    val koin =
        koinApplication {
            modules(ground(config, store, clock))
            modules(parts.map(Part::module))
            modules(replacements)
        }.koin
    val operations = koin.get<Operations>()
    parts.forEach { it.operations(operations, koin) }
    val jobs = koin.get<Jobs>()
    parts.forEach { it.jobs(jobs, koin) }
    jobs.regularly("forget", every = 6.hours) {
        koin.get<Limits>().forget()
        koin.get<Idempotency>().forget()
    }
    if (operations.open.isNotEmpty()) {
        LoggerFactory.getLogger("masroof").warn("Answered with examples: {}", operations.open.joinToString())
    }

    installAnswers()
    routing {
        route("/api") {
            serve(operations, Ground(koin.get(), koin.get(), koin.get(), koin.get(), config.trustedProxies))
            docs(koin.get())
        }
    }
    if (background) {
        launch { jobs.run() }
        for (part in parts) part.background?.let { work -> launch { work(koin) } }
    }
    monitor.subscribe(ApplicationStopping) { koin.close() }
    return koin
}

private fun ground(
    config: Config,
    store: Store,
    clock: Clock,
): Module =
    module {
        single { config }
        single { store }
        single<Clock> { DatabaseClock(clock) }
        single { Contract.load() }
        single { Operations(get()) }
        single { Limits(get(), get()) }
        single { Idempotency(get(), get()) }
        single { KnownAnswers(get()) }
        single { Rush(get()) }
        single { Jobs(get(), get()) }
    }

/** PostgreSQL keeps millionths of a second. A finer moment would come back from it as another one than was answered before. */
private class DatabaseClock(
    private val clock: Clock,
) : Clock {
    override fun now(): Instant {
        val now = clock.now()
        return Instant.fromEpochSeconds(now.epochSeconds, now.nanosecondsOfSecond / NANOS_OF_A_MICRO * NANOS_OF_A_MICRO)
    }

    private companion object {
        const val NANOS_OF_A_MICRO = 1_000
    }
}
