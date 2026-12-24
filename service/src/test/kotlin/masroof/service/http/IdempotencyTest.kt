package masroof.service.http

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import masroof.core.expense.Role
import masroof.service.TestClock
import masroof.service.TestDatabase
import masroof.service.api.ProblemCode
import masroof.service.db.RateWindowTable
import masroof.service.service
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.days
import kotlin.uuid.Uuid

class IdempotencyTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }
        val clock = TestClock()
        val idempotency = Idempotency(store, clock)
        val content = ByteArray(32) { 1 }

        suspend fun somebody(): Caller {
            var caller: Caller? = null
            service(store, clock) {
                val person = visitor(Role.employee).person
                caller = Caller(person.id, Uuid.random(), person.role, person.departmentId, Uuid.random())
            }
            return caller!!
        }

        "twenty copies of a request at the same moment happen once and get one answer" {
            val caller = somebody()
            val key = Uuid.random()
            val times = AtomicInteger()
            val done =
                coroutineScope {
                    List(20) {
                        async(Dispatchers.Default) {
                            idempotency.once(caller, key, content) {
                                Thread.sleep(50)
                                created(times.incrementAndGet())
                            }
                        }
                    }.awaitAll()
                }
            times.get() shouldBe 1
            done.map { it.answer }.toSet().size shouldBe 1
            done.count { !it.replayed } shouldBe 1
        }

        "the same key for something else is refused" {
            val caller = somebody()
            val key = Uuid.random()
            idempotency.once(caller, key, content) { nothing() }
            shouldThrow<ProblemException> { idempotency.once(caller, key, ByteArray(32)) { nothing() } }.code shouldBe
                ProblemCode.key_reused
        }

        "two people may have the same key" {
            val key = Uuid.random()
            listOf(somebody(), somebody()).map { idempotency.once(it, key, content) { ok("done") }.replayed } shouldBe
                listOf(false, false)
        }

        "work that fails leaves nothing behind, and the same key can try again" {
            val caller = somebody()
            val key = Uuid.random()
            shouldThrow<ProblemException> {
                idempotency.once(caller, key, content) {
                    RateWindowTable.insert {
                        it[RateWindowTable.key] = "half done"
                        it[startsAt] = clock.now()
                        it[hits] = 1
                    }
                    refuse(ProblemCode.wrong_state)
                }
            }
            store.read { RateWindowTable.selectAll().where { RateWindowTable.key eq "half done" }.empty() } shouldBe true
            idempotency.once(caller, key, content) { ok("now") }.replayed shouldBe false
        }

        "a key is remembered for three days" {
            val caller = somebody()
            val key = Uuid.random()
            idempotency.once(caller, key, content) { ok("first") }
            clock.advance(2.days)
            idempotency.forget()
            idempotency.once(caller, key, content) { ok("second") }.replayed shouldBe true
            clock.advance(2.days)
            idempotency.forget()
            idempotency.once(caller, key, content) { ok("third") }.replayed shouldBe false
        }
    })
