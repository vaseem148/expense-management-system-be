package masroof.service.admin

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import masroof.core.expense.PaidWith
import masroof.core.expense.Role
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.aed
import masroof.service.api.Activity
import masroof.service.api.ActivityGroup
import masroof.service.api.ActivityKind
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.Page
import masroof.service.api.ProblemCode
import masroof.service.api.TransactionAction
import masroof.service.callerOf
import masroof.service.card
import masroof.service.card.act
import masroof.service.colleagueOfAll
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.PersonTable
import masroof.service.deleted
import masroof.service.emptyWorlds
import masroof.service.paid
import masroof.service.service
import masroof.service.spent
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Instant
import kotlin.uuid.Uuid

private suspend fun Visitor.activity(query: String = "limit=100"): Page<Activity> = get("/activity?$query").body()

private suspend fun Visitor.about(query: String): List<String> = activity(query).items.map { it.about }

/** A line as another part of the service writes it. */
private suspend fun ServiceScope.told(
    kind: ActivityKind,
    about: String,
    at: String = "2026-12-24T08:00:00Z",
    by: Uuid? = null,
    owner: Uuid? = null,
    link: Link? = null,
) = store.write {
    val person = by ?: owner
    val world =
        person?.let { PersonTable.select(PersonTable.worldId).where { PersonTable.id eq it }.single()[PersonTable.worldId] }
            ?: COMPANY_WORLD
    ActivityLog.add(this, world, kind, Instant.parse(at), by, about, link, owner, aed("1.00"))
}

class ActivityReaderTest :
    StringSpec({
        "each filter keeps what it says" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee)
                    told(ActivityKind.claim_submitted, "claim", "2026-12-20T08:00:00Z", by = karim.id, owner = karim.id)
                    told(ActivityKind.card_paid, "card", "2026-12-21T08:00:00Z", owner = karim.id)
                    told(ActivityKind.payment_paid, "payment", "2026-12-22T08:00:00Z", by = meera.id)
                    // Half past midnight on the 24th in Dubai.
                    told(ActivityKind.rule_changed, "rule", "2026-12-23T20:30:00Z", by = meera.id)

                    meera.about("") shouldContainExactly listOf("rule", "payment", "card", "claim")
                    meera.about("limit=2&page=2") shouldContainExactly listOf("card", "claim")
                    meera.activity("limit=2&page=2").total shouldBe 4
                    meera.about("group=claims") shouldContainExactly listOf("claim")
                    meera.about("group=cards") shouldContainExactly listOf("card")
                    meera.about("group=money") shouldContainExactly listOf("payment")
                    meera.about("group=settings") shouldContainExactly listOf("rule")
                    meera.about("kind=payment_paid") shouldContainExactly listOf("payment")
                    meera.about("kind=payment_paid&group=claims").shouldBeEmpty()
                    meera.about("personId=${meera.id}") shouldContainExactly listOf("rule", "payment")
                    meera.about("personId=${karim.id}") shouldContainExactly listOf("card", "claim")
                    meera.about("from=2026-12-24") shouldContainExactly listOf("rule")
                    meera.about("from=2026-12-21&to=2026-12-23") shouldContainExactly listOf("payment", "card")
                    karim.get("/activity").problem.code shouldBe ProblemCode.forbidden
                    meera
                        .colleague(Role.manager)
                        .get("/activity")
                        .problem.code shouldBe ProblemCode.forbidden
                    visitor(Role.finance).activity().total shouldBe 0
                }
            }
        }

        "what somebody has only captured is not told, and a link leads only where one may go" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val meera = visitor(Role.finance)
                    val karim = meera.colleague(Role.employee)
                    val draft = spent(karim.id, aed("10.00"), paidWith = PaidWith.own_money)
                    val link = Link(LinkKind.expense, draft.id.toString())
                    told(ActivityKind.expense_created, "captured", by = karim.id, owner = karim.id, link = link)
                    told(ActivityKind.vat_decided, "decided", by = meera.id, owner = karim.id, link = link)
                    told(ActivityKind.expense_created, "her own", by = meera.id, owner = meera.id)
                    val shown = meera.activity().items
                    shown.none { it.about == "captured" } shouldBe true
                    shown.any { it.about == "her own" } shouldBe true
                    shown.single { it.about == "decided" }.link.shouldBeNull()

                    val payment = paid(card(karim.id), aed("70.00"), merchant = "SHOES")
                    karim.act(payment, TransactionAction.private)
                    val told = meera.activity("group=cards").items
                    told.map { it.kind } shouldContainExactly listOf(ActivityKind.card_private, ActivityKind.card_paid)
                    told.map { it.by?.id } shouldContainExactly listOf(karim.id, null)
                    told.first().link shouldBe Link(LinkKind.transaction, payment.toString())
                    told.first().amount shouldBe aed("70.00")

                    val mine = store.read { ActivityReader().mine(this, callerOf(karim.id), 10) }
                    mine.map { it.about } shouldContainExactly
                        listOf("SHOES", "SHOES", "decided", "captured", "Saffron Table Restaurant")
                    mine.last().link.shouldNotBeNull()
                    deleted(draft)
                    store
                        .read { ActivityReader().mine(this, callerOf(karim.id), 10) }
                        .last()
                        .link
                        .shouldBeNull()
                }
            }
        }

        "every kind belongs to one group" {
            ActivityGroup.entries.flatMap(ActivityReader::kindsOf).toSet() shouldBe ActivityKind.entries.toSet()
            ActivityGroup.entries.sumOf { ActivityReader.kindsOf(it).size } shouldBe ActivityKind.entries.size
        }

        "the company that all see is told to everybody" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    told(ActivityKind.claim_approved, "shared", by = colleagueOfAll(Role.manager))
                    visitor(Role.finance).about("") shouldContainExactly listOf("shared")
                    visitor(Role.admin).about("") shouldContainExactly listOf("shared")
                }
            }
        }
    })
