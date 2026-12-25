package masroof.service.http

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.longs.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.http.HttpHeaders
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.plus
import masroof.core.calendar.Dubai
import masroof.core.expense.Role
import masroof.service.Reply
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.CardList
import masroof.service.api.ProblemCode
import masroof.service.card
import masroof.service.changed
import masroof.service.db.PersonTable
import masroof.service.paid
import masroof.service.service
import masroof.service.signedIn
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Duration.Companion.minutes

private val Reply.tag: String get() = headers[HttpHeaders.ETag].shouldNotBeNull()

private suspend fun Visitor.cards(tag: String): Reply = get("/cards", mapOf(HttpHeaders.IfNoneMatch to tag))

class KnownAnswersTest :
    StringSpec({
        "an open page asks again and nobody works, until somebody writes" {
            TestDatabase.create().use { store ->
                service(store) {
                    val known = koin.get<KnownAnswers>()
                    val karim = visitor(Role.employee)
                    val card = card(karim.id)
                    val tag = karim.get("/cards").tag
                    // Somebody else may write to another database of this PostgreSQL just now; then the server looks once more.
                    var asked = 0
                    while (known.spared == 0L && asked++ < 500) karim.cards(tag).status shouldBe 304
                    known.spared shouldBeGreaterThan 0

                    // Written behind the back of the server, as another server would.
                    paid(card, aed("12.00"))
                    val later = karim.cards(tag)
                    later.status shouldBe 200
                    later.tag shouldNotBe tag
                    later
                        .body<CardList>()
                        .items
                        .single()
                        .spent shouldBe aed("12.00")
                }
            }
        }

        "what somebody may not see any more is not remembered for them" {
            TestDatabase.create().use { store ->
                service(store) {
                    val karim = visitor(Role.employee)
                    val tag = karim.get("/cards").tag
                    store.write { PersonTable.update({ PersonTable.id eq karim.id }) { it[active] = false } }
                    karim.cards(tag).problem.code shouldBe ProblemCode.signed_out
                }
            }
        }

        "a new day is asked for again, although nobody has written: the cards may begin a new month" {
            TestDatabase.create().use { store ->
                service(store) {
                    val known = koin.get<KnownAnswers>()
                    val karim = visitor(Role.employee)
                    paid(card(karim.id), aed("12.00"))
                    val midnight = Dubai.startOf(Dubai.today(clock).plus(DatePeriod(days = 1)))
                    clock.advance(midnight - clock.now() - 2.minutes)
                    val late = signedIn(karim.id)
                    val tag = late.get("/cards").tag
                    clock.advance(4.minutes)
                    val before = known.spared
                    late.cards(tag).status shouldBe 304
                    known.spared shouldBe before
                }
            }
        }
    })
