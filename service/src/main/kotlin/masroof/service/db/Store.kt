package masroof.service.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.sql.Connection
import java.util.concurrent.Executors

/**
 * The only door to PostgreSQL. A transaction is an ordinary blocking function on a virtual thread: inside it nothing can
 * suspend, so nobody can wait for Claude, a file or another service while a row is locked.
 */
class Store private constructor(
    private val pool: HikariDataSource,
    private val dispatcher: CoroutineDispatcher,
) : AutoCloseable {
    private val database: Database = Database.connect(pool)

    /** Reads and writes. READ COMMITTED; what must not change in between is locked (see the lock order in the README). */
    suspend fun <T> write(block: JdbcTransaction.() -> T): T =
        withContext(dispatcher) {
            transaction(database, Connection.TRANSACTION_READ_COMMITTED, readOnly = false) {
                maxAttempts = 1
                block()
            }
        }

    /** Reads only, and sees one state of the database from the first query to the last. */
    suspend fun <T> read(block: JdbcTransaction.() -> T): T =
        withContext(dispatcher) {
            transaction(database, Connection.TRANSACTION_REPEATABLE_READ, readOnly = true) {
                maxAttempts = 1
                block()
            }
        }

    /** True when the database answers within two seconds. */
    suspend fun isUp(): Boolean =
        withContext(dispatcher) {
            runCatching { pool.connection.use { it.isValid(2) } }.getOrDefault(false)
        }

    override fun close() {
        pool.close()
    }

    companion object {
        /** Connects, brings the schema up to date and returns the store. */
        fun open(
            url: String,
            poolSize: Int,
        ): Store {
            val address = DatabaseUrl.parse(url)
            val pool =
                HikariDataSource(
                    HikariConfig().apply {
                        jdbcUrl = address.jdbc
                        address.user?.let { username = it }
                        address.password?.let { password = it }
                        maximumPoolSize = poolSize
                        minimumIdle = 1
                        connectionTimeout = 10_000
                        // A free database goes to sleep. Connections that were idle for longer are not trusted.
                        idleTimeout = 120_000
                        maxLifetime = 600_000
                        addDataSourceProperty("ApplicationName", "masroof")
                        addDataSourceProperty("reWriteBatchedInserts", "true")
                    },
                )
            Flyway
                .configure()
                .dataSource(pool)
                .locations("classpath:db/migration")
                .load()
                .migrate()
            return Store(pool, Executors.newVirtualThreadPerTaskExecutor().asCoroutineDispatcher())
        }
    }
}
