package masroof.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** All of them at the same moment, each on a thread of its own; the answers in the order of the questions. */
suspend fun <T> together(all: List<suspend () -> T>): List<T> =
    coroutineScope {
        val gate = CompletableDeferred<Unit>()
        val running =
            all.map { press ->
                async(Dispatchers.IO) {
                    gate.await()
                    press()
                }
            }
        gate.complete(Unit)
        running.awaitAll()
    }

/** [swapped] starts the second first, so that both have their chance to be the faster one. */
suspend fun <T> together(
    one: suspend () -> T,
    other: suspend () -> T,
    swapped: Boolean = false,
): List<T> = if (swapped) together(listOf(other, one)).reversed() else together(listOf(one, other))
