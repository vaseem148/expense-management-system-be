package masroof.service.demo

import masroof.service.Config
import masroof.service.Part
import masroof.service.claim.ClaimWatch
import masroof.service.db.Store
import masroof.service.jobs.Jobs
import masroof.service.session.WorldMaker
import org.koin.dsl.module
import kotlin.time.Duration.Companion.hours

/** The made-up company, its life, and the small worlds of the visitors. Without DEMO nothing of it happens. */
val demoPart =
    Part(
        module =
            module {
                single { DemoCompany(get(), get()) }
                single { Bell(get(), get()) }
                single<ClaimWatch> { get<Bell>() }
                single<WorldMaker> { VisitorWorlds() }
                single { Colleagues(get(), get(), get(), get()) }
            },
        jobs = { koin ->
            if (koin.get<Config>().demo) {
                val company = koin.get<DemoCompany>()
                val store = koin.get<Store>()

                // One piece at a time, so that somebody's receipt does not have to wait for the whole company.
                on("demo") {
                    val next = company.goOn()
                    store.write { add("demo", runAt = next, dedupeKey = "demo") }
                }
                regularly("demo-wakes", every = 1.hours) { store.write { add("demo", dedupeKey = "demo") } }

                val colleagues = koin.get<Colleagues>()
                on(Bell.CLAIM) { store.write { colleagues.lookAt(this, Bell.about(it)) } }
                on(Bell.PAY) { store.write { colleagues.pay(this, Bell.about(it)) } }
                on(Bell.PAID) { store.write { colleagues.paid(this, Bell.about(it)) } }
            }
        },
    )
