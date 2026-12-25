package masroof.service.reading

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import masroof.core.expense.Role
import masroof.core.receipt.ReaderHints
import masroof.service.TestClock
import masroof.service.TestDatabase
import masroof.service.api.ReadingState
import masroof.service.api.SampleId
import masroof.service.api.SampleRequest
import masroof.service.db.ReceiptTable
import masroof.service.files.DatabaseFiles
import masroof.service.files.FileType
import masroof.service.reading.ReadingQueue.finish
import masroof.service.reading.ReadingQueue.giveUp
import masroof.service.reading.ReadingQueue.handBack
import masroof.service.reading.ReadingQueue.nextTurnAt
import masroof.service.reading.ReadingQueue.takeTurn
import masroof.service.receipt.ReceiptFiles
import masroof.service.service
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class ReadingQueueTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }
        val clock = TestClock()

        suspend fun stateOf(id: Uuid) =
            store.read { ReceiptTable.select(ReceiptTable.state).where { ReceiptTable.id eq id }.single()[ReceiptTable.state] }

        suspend fun waiting(count: Int): List<Uuid> {
            store.write { ReceiptTable.deleteAll() }
            val ids = List(count) { Uuid.random() }
            service(store, clock) {
                val karim = visitor(Role.employee)
                for (id in ids) {
                    karim.post("/receipts/sample", SampleRequest(id, SampleId.taxi))
                    clock.advance(1.seconds)
                }
            }
            return ids
        }

        "many servers at once: every receipt has one reader" {
            val ids = waiting(6)
            val turns = coroutineScope { List(12) { async { store.write { takeTurn(clock.now()) } } }.awaitAll() }
            turns.mapNotNull { it?.receiptId } shouldContainExactlyInAnyOrder ids
        }

        "the one that waited longest comes first" {
            val ids = waiting(3)
            List(3) { store.write { takeTurn(clock.now()) }?.receiptId } shouldBe ids
        }

        "a server that dies loses nothing, and its late answer does not count" {
            val id = waiting(1).single()
            val dead = store.write { takeTurn(clock.now()) }!!
            store.write { takeTurn(clock.now()) } shouldBe null
            store.read { nextTurnAt() }!! - clock.now() shouldBe 3.minutes

            clock.advance(3.minutes)
            val next = store.write { takeTurn(clock.now()) }!!
            next.receiptId shouldBe id
            next.attempt shouldBe 2
            store.write { finish(dead, readingOfNothing()) } shouldBe false
            stateOf(id) shouldBe ReadingState.reading
            store.write { finish(next, readingOfNothing()) } shouldBe true
            stateOf(id) shouldBe ReadingState.done
            store.read { nextTurnAt() } shouldBe null
        }

        "after three times it is given up" {
            val id = waiting(1).single()
            repeat(3) {
                val turn = store.write { takeTurn(clock.now()) }!!
                store.write { giveUp(turn, clock.now(), forGood = false) }
                // Not at once: what was in the way may need a moment.
                store.write { takeTurn(clock.now()) } shouldBe null
                clock.advance(1.minutes)
            }
            stateOf(id) shouldBe ReadingState.failed
        }

        "a receipt that kills its server every time does not stop the others" {
            val (bad, good) = waiting(2)
            repeat(3) {
                store.write { takeTurn(clock.now()) }?.receiptId shouldBe bad
                clock.advance(3.minutes)
            }
            store.write { takeTurn(clock.now()) }?.receiptId shouldBe good
            stateOf(bad) shouldBe ReadingState.failed
        }

        "a server that goes down in peace hands its receipt back at once" {
            val id = waiting(1).single()
            val turn = store.write { takeTurn(clock.now()) }!!
            store.write { handBack(turn, clock.now()) } shouldBe true
            store.write { takeTurn(clock.now()) }?.run { receiptId to attempt } shouldBe (id to 1)
        }

        "where a reader cannot be loaded at all, receipts fail and the desk goes on" {
            val ids = waiting(2)
            val broken =
                object : ClaudeReader {
                    override suspend fun read(
                        type: FileType,
                        bytes: ByteArray,
                        hints: ReaderHints,
                    ): ClaudeReader.Outcome = throw NoClassDefFoundError("a library that is not there")
                }
            Ocr().use { ocr ->
                val readings = Readings(store, ReceiptFiles(DatabaseFiles(store, clock)), OwnReader(ocr), broken, clock)
                val desk = ReadingDesk(store, clock, readings)
                repeat(2 * ReadingQueue.MOST_ATTEMPTS) {
                    desk.readNext() shouldBe true
                    clock.advance(1.minutes)
                }
                desk.readNext() shouldBe false
            }
            ids.map { stateOf(it) } shouldBe listOf(ReadingState.failed, ReadingState.failed)
        }
    })
