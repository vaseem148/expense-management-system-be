package masroof.service.reading

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import masroof.service.db.Store
import masroof.service.files.RefusedFile
import masroof.service.reading.ReadingQueue.finish
import masroof.service.reading.ReadingQueue.giveUp
import masroof.service.reading.ReadingQueue.handBack
import masroof.service.reading.ReadingQueue.nextTurnAt
import masroof.service.reading.ReadingQueue.takeTurn
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Reads the receipts that wait, one after the other. It sleeps while there is nothing to do and asks the database only when it was woken, or
 * when a receipt becomes due: a free database that is asked every second can never go to sleep itself.
 */
class ReadingDesk(
    private val store: Store,
    private val clock: Clock,
    private val readings: Readings,
) {
    private val bell = Channel<Unit>(Channel.CONFLATED)
    private val log = LoggerFactory.getLogger(ReadingDesk::class.java)

    /** Called after the transaction that put something into the queue. */
    fun wake() {
        bell.trySend(Unit)
    }

    /** Runs as long as the server does. */
    suspend fun run(): Unit =
        coroutineScope {
            launch { getReady() }
            while (true) {
                try {
                    if (!readNext()) waitForWork()
                } catch (stop: CancellationException) {
                    throw stop
                } catch (trouble: Exception) {
                    // The database may be away for a moment. The queue is in there, nothing is lost.
                    log.warn("The receipts that wait cannot be read now: {}", trouble.toString())
                    delay(10.seconds)
                }
            }
        }

    /** Not at once: whoever has woken the server up wants to see a first page before anything else. */
    private suspend fun getReady() {
        delay(20.seconds)
        try {
            readings.warmUp()
        } catch (stop: CancellationException) {
            throw stop
        } catch (broken: Throwable) {
            log.error("Our own reader does not work on this machine, so no picture can be read", broken)
        }
    }

    /** Reads one receipt; false when none waits. */
    suspend fun readNext(): Boolean {
        val turn = store.write { takeTurn(clock.now()) } ?: return false
        try {
            val reading = readings.read(turn)
            store.write {
                if (reading == null) giveUp(turn, clock.now(), forGood = true) else finish(turn, reading)
            }
        } catch (stop: CancellationException) {
            withContext(NonCancellable) { withTimeoutOrNull(2.seconds) { store.write { handBack(turn, clock.now()) } } }
            throw stop
        } catch (broken: Throwable) {
            // Also an error: where the recogniser cannot be loaded, a receipt fails, and the next one is still looked at.
            log.warn("Receipt {} could not be read, attempt {}", turn.receiptId, turn.attempt, broken)
            store.write { giveUp(turn, clock.now(), forGood = broken is RefusedFile) }
        }
        return true
    }

    private suspend fun waitForWork() {
        val due = store.read { nextTurnAt() }
        val patience = if (due == null) 30.minutes else (due - clock.now()).coerceIn(200.milliseconds, 5.minutes)
        withTimeoutOrNull(patience) { bell.receive() }
    }
}
