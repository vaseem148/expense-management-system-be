package masroof.service.account

import masroof.service.Config
import masroof.service.Part
import masroof.service.http.nothing
import org.koin.dsl.module

/** The own account of somebody who is signed in. */
val accountPart =
    Part(
        module =
            module {
                single { Accounts(get(), get(), get(), get()) }
                single { FirstAdministrator(get(), get(), get(), get<Config>().firstAdmin) }
            },
        operations = { koin ->
            val accounts = koin.get<Accounts>()

            on("changePassword") {
                accounts.changePassword(caller, body())
                nothing()
            }
        },
    )
