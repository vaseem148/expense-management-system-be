package masroof.service

import masroof.service.http.Operations
import masroof.service.jobs.Jobs
import org.koin.core.Koin
import org.koin.core.module.Module

/**
 * One part of the service: what it is made of, which operations of the contract it answers, and what it does in the background.
 * A new part is added to the list in App.kt and nowhere else.
 */
class Part(
    val module: Module,
    val operations: Operations.(Koin) -> Unit = {},
    val jobs: Jobs.(Koin) -> Unit = {},
    /** Runs beside the jobs for as long as the server does: for work that must not wait for them. */
    val background: (suspend (Koin) -> Unit)? = null,
)
