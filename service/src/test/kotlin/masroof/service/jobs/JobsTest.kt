package masroof.service.jobs

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import masroof.service.TestClock
import masroof.service.TestDatabase
import masroof.service.db.JobState
import masroof.service.db.JobTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class JobsTest :
    StringSpec({
        val clock = TestClock()

        fun payload(number: Int) = JsonObject(mapOf("number" to JsonPrimitive(number)))

        "a job exists exactly when the transaction that wrote it was committed" {
            TestDatabase.create().use { store ->
                val done = ConcurrentLinkedQueue<JsonObject>()
                val jobs = Jobs(store, clock).apply { on("print") { done += it } }
                store.write { jobs.add("print", payload(1)) }
                runCatching {
                    store.write {
                        jobs.add("print", payload(2))
                        error("changed my mind")
                    }
                }
                jobs.runDue()
                done.toList() shouldContainExactly listOf(payload(1))
                store.read { JobTable.selectAll().empty() } shouldBe true
            }
        }

        "a job that fails is tried again later, three times in all" {
            TestDatabase.create().use { store ->
                var times = 0
                val jobs =
                    Jobs(store, clock).apply {
                        on("fail") {
                            times++
                            error("no luck")
                        }
                    }
                store.write { jobs.add("fail") }
                jobs.runDue()
                times shouldBe 1
                repeat(3) {
                    clock.advance(10.minutes)
                    jobs.runDue()
                }
                times shouldBe 3
                store.read { JobTable.selectAll().single()[JobTable.state] } shouldBe JobState.failed
            }
        }

        "the same work waits once, and four runners share what is there" {
            TestDatabase.create().use { store ->
                val done = ConcurrentLinkedQueue<JsonObject>()
                val runners = List(4) { Jobs(store, clock).apply { on("count") { done += it } } }
                store.write { repeat(5) { runners.first().add("count", payload(0), dedupeKey = "same") } }
                store.write { for (number in 1..40) runners.first().add("count", payload(number)) }
                coroutineScope { runners.map { async(Dispatchers.Default) { it.runDue() } }.awaitAll() }
                done.map { it.getValue("number").toString().toInt() }.sorted() shouldContainExactly (0..40).toList()
            }
        }

        "a job whose server died is taken again when its lease has run out" {
            TestDatabase.create().use { store ->
                var times = 0
                val dead = Jobs(store, clock).apply { on("work") { delay(1.hours) } }
                val alive = Jobs(store, clock).apply { on("work") { times++ } }
                store.write { dead.add("work") }
                coroutineScope {
                    val runner = launch(Dispatchers.Default) { dead.runDue() }
                    while (store.read { JobTable.selectAll().single()[JobTable.state] } != JobState.running) delay(20)
                    runner.cancelAndJoin()
                }
                alive.runDue()
                times shouldBe 0
                clock.advance(6.minutes)
                alive.runDue()
                times shouldBe 1
            }
        }

        "regular work comes again, and the runner wakes up when somebody adds a job" {
            TestDatabase.create().use { store ->
                var regular = 0
                val done = ConcurrentLinkedQueue<JsonObject>()
                val jobs =
                    Jobs(store, clock).apply {
                        regularly("tidy", every = 1.hours) { regular++ }
                        on("print") { done += it }
                    }
                coroutineScope {
                    val runner = launch(Dispatchers.Default) { jobs.run() }
                    var waited = 0
                    while (regular < 1 && waited++ < 200) delay(20)
                    store.write { jobs.add("print", payload(1)) }
                    waited = 0
                    while (done.isEmpty() && waited++ < 200) delay(20)
                    runner.cancelAndJoin()
                    waited shouldBeLessThan 200
                }
                regular shouldBe 1
                clock.advance(1.hours)
                jobs.runDue()
                regular shouldBe 2
            }
        }
    })
