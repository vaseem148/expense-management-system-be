package masroof.service.demo

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import masroof.core.expense.Role
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.db.ClaimTable
import masroof.service.db.ExpenseTable
import masroof.service.db.Store
import masroof.service.service
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.measureTimedValue
import kotlin.uuid.Uuid

private suspend fun Visitor.idsAt(path: String): List<String> {
    val reply = get(path)
    reply.status shouldBe 200
    return Json
        .parseToJsonElement(reply.text)
        .jsonObject
        .getValue("items")
        .jsonArray
        .map { it.toString() }
}

class VisitorWorldsTest :
    StringSpec({
        val store = autoClose(TestDatabase.create())

        "whoever comes in finds something on every page" {
            service(store, worlds = VisitorWorlds()) {
                // The first one pays for loading the classes.
                visitor(Role.employee)
                for (role in Role.entries) {
                    val (visitor, time) = measureTimedValue { visitor(role) }
                    time.inWholeMilliseconds shouldBeLessThan 1_000
                    val pages =
                        listOf("/expenses", "/claims", "/cards/transactions") +
                            when (role) {
                                Role.employee -> emptyList()
                                Role.manager -> listOf("/approvals")
                                Role.finance -> listOf("/approvals", "/payments", "/activity")
                                Role.admin -> listOf("/payments", "/people", "/rules", "/activity")
                            }
                    visitor.get("/home").status shouldBe 200
                    for (page in pages) withClue("$role $page") { visitor.idsAt(page).shouldNotBeEmpty() }
                }
            }
        }

        "two who come at the same moment have nothing in common" {
            service(store, worlds = VisitorWorlds()) {
                val one = visitor(Role.employee)
                val other = visitor(Role.employee)
                val both = listOf(one, other).map { visitor -> things(store, visitor.id) }
                both[0].intersect(both[1]).shouldBeEmpty()
                for (id in both[1]) {
                    (one.get("/expenses/$id").status to one.get("/claims/$id").status) shouldBe (404 to 404)
                }
            }
        }
    })

private suspend fun things(
    store: Store,
    ownerId: Uuid,
): Set<Uuid> =
    store.read {
        val claims = ClaimTable.select(ClaimTable.id).where { ClaimTable.ownerId eq ownerId }.map { it[ClaimTable.id] }
        claims.toSet() +
            ExpenseTable.select(ExpenseTable.id).where { ExpenseTable.ownerId eq ownerId }.map { it[ExpenseTable.id] }
    }
