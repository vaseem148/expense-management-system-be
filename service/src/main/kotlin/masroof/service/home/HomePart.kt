package masroof.service.home

import masroof.service.Part
import masroof.service.db.Store
import masroof.service.http.ok
import org.koin.dsl.module

/** The first screen of everybody. */
val homePart =
    Part(
        module = module { single { Homes(get()) } },
        operations = { koin ->
            val store = koin.get<Store>()
            val homes = koin.get<Homes>()

            on("getHome") { store.read { ok(homes.of(this, caller, month("month"))) } }
        },
    )
