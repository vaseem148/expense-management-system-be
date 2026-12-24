package masroof.service.db

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import masroof.core.expense.PictureHash
import masroof.core.expense.Role
import masroof.service.TestDatabase
import masroof.service.service
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.exceptions.ExposedSQLException
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Instant
import kotlin.uuid.Uuid

class SchemaTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "the tables of the program are the tables of the database" {
            val inDatabase =
                store
                    .read {
                        exec(
                            "select table_name, column_name, is_nullable from information_schema.columns where table_schema = 'public'",
                        ) { rows ->
                            generateSequence {
                                if (rows.next()) {
                                    Triple(
                                        rows.getString(1),
                                        rows.getString(2),
                                        rows.getString(3) == "YES",
                                    )
                                } else {
                                    null
                                }
                            }.toList()
                        }.orEmpty()
                    }.filter { it.first != "flyway_schema_history" }
                    .groupBy { it.first }
            inDatabase.keys shouldBe tables.map(Table::tableName).toSet()
            for (table in tables) {
                val columns = inDatabase.getValue(table.tableName)
                withClue(table.tableName) {
                    table.columns.map { it.name }.toSet() shouldBe columns.map { it.second }.toSet()
                    // PostgreSQL does not say which columns of a view can be null.
                    if (table !in views) {
                        table.columns
                            .filter { it.columnType.nullable }
                            .map { it.name }
                            .toSet() shouldBe
                            columns.filter { it.third }.map { it.second }.toSet()
                    }
                }
            }
        }

        "a moment and the bits of a picture come back as they were" {
            val moment = Instant.parse("2026-12-24T20:15:30.123456Z")
            val bits = PictureHash("0f".repeat(32))
            service(store) {
                val karim = visitor(Role.employee)
                val receipt = Uuid.generateV7()
                store.write {
                    ReceiptTable.insert {
                        it[id] = receipt
                        it[worldId] = karim.worldOf()
                        it[ownerId] = karim.id
                        it[state] = masroof.service.api.ReadingState.waiting
                        it[mediaType] = "image/png"
                        it[sizeBytes] = 10
                        it[width] = 10
                        it[height] = 10
                        it[pages] = 1
                        it[sha256] = ByteArray(32)
                        it[pictureHash] = bits
                        it[fileKey] = "receipts/$receipt"
                        it[queuedAt] = moment
                        it[capturedAt] = moment
                        it[createdAt] = moment
                    }
                }
                val row = store.read { ReceiptTable.selectAll().where { ReceiptTable.id eq receipt }.single() }
                row[ReceiptTable.capturedAt] shouldBe moment
                row[ReceiptTable.pictureHash] shouldBe bits
            }
        }

        "the database itself refuses that somebody approves the own claim, and forgets a visitor but never the company" {
            service(store) {
                val noura = visitor(Role.manager)
                val claim = Uuid.generateV7()
                val world = store.write { noura.worldOf() }
                store.write {
                    ClaimTable.insert {
                        it[id] = claim
                        it[worldId] = world
                        it[ownerId] = noura.id
                        it[title] = "Client visits"
                        it[createdAt] = clock.now()
                        it[updatedAt] = clock.now()
                    }
                }
                shouldThrow<ExposedSQLException> {
                    store.write {
                        ClaimTable.update({ ClaimTable.id eq claim }) {
                            it[managerBy] = noura.id
                            it[managerAt] = clock.now()
                        }
                    }
                }
                store.write { exec("select forget_world('$world')") {} }
                store.read { PersonTable.selectAll().where { PersonTable.worldId eq world }.empty() } shouldBe true
                shouldThrow<ExposedSQLException> { store.write { exec("select forget_world('$COMPANY_WORLD')") {} } }
            }
        }
    }) {
    private companion object {
        val views = listOf(ClaimSumView, SpendView, RepaymentOpenView)
        val tables: List<Table> =
            views +
                listOf(
                    WorldTable,
                    CompanyTable,
                    DepartmentTable,
                    PersonTable,
                    SessionTable,
                    RefreshTokenTable,
                    RateWindowTable,
                    IdempotentRequestTable,
                    CategoryTable,
                    RuleTable,
                    BudgetTable,
                    ClaimTable,
                    ClaimEventTable,
                    ExpenseTable,
                    FindingTable,
                    ReceiptTable,
                    StoredFileTable,
                    CardTable,
                    CardTransactionTable,
                    MatchCandidateTable,
                    RefusedPairTable,
                    PaymentBatchTable,
                    PaymentLineTable,
                    PaymentClaimTable,
                    RepaymentTable,
                    RepaymentPartTable,
                    ActivityTable,
                    JobTable,
                    NumberCounterTable,
                    DemoStateTable,
                )

        fun masroof.service.Visitor.worldOf(): Uuid =
            PersonTable.select(PersonTable.worldId).where { PersonTable.id eq person.id }.single()[PersonTable.worldId]
    }
}
