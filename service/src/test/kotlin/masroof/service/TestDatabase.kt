package masroof.service

import masroof.devdb.EmbeddedDatabase
import masroof.service.db.DatabaseUrl
import masroof.service.db.Store
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.hours

/**
 * Real PostgreSQL for the tests: the one in TEST_DATABASE_URL (CI) or an embedded one. The schema is made once in a template;
 * every spec gets its own copy of it, which takes some milliseconds and cannot disturb another spec.
 *
 * On a server that others use as well nothing is left behind: a run drops its databases at its end, and at its beginning those of runs
 * that were killed. TEST_DATABASE_PREFIX keeps two people apart.
 */
object TestDatabase {
    private val counter = AtomicInteger()
    private val prefix = System.getenv("TEST_DATABASE_PREFIX")?.takeIf(String::isNotBlank) ?: "masroof_test"
    private val run = System.currentTimeMillis().toString(RADIX)

    private val server: String by lazy {
        val given = System.getenv("TEST_DATABASE_URL")?.takeIf(String::isNotBlank)
        if (given != null) {
            Runtime.getRuntime().addShutdownHook(Thread { tidy(given) { it == run } })
            given.also { tidy(it, ::isForgotten) }
        } else {
            EmbeddedDatabase.forTests().let { database ->
                Runtime.getRuntime().addShutdownHook(Thread { database.close() })
                EmbeddedDatabase.urlOf(database, "postgres")
            }
        }
    }

    private val template: String by lazy {
        val name = "${prefix}_${run}_template"
        connect(server).use { it.createStatement().execute("create database $name") }
        Store.open(urlOf(name), poolSize = 2).close()
        name
    }

    fun create(): Store {
        val from = template
        val name = "${prefix}_${run}_${counter.incrementAndGet()}"
        connect(server).use { it.createStatement().execute("create database $name template $from") }
        return Store.open(urlOf(name), poolSize = 8)
    }

    private fun isForgotten(run: String): Boolean {
        val began = run.toLongOrNull(RADIX) ?: return false
        return System.currentTimeMillis() - began > 2.hours.inWholeMilliseconds
    }

    /** A database that cannot be dropped now is dropped by a later run; no test fails because of it. */
    private fun tidy(
        server: String,
        which: (run: String) -> Boolean,
    ) {
        try {
            drop(server, which)
        } catch (cause: SQLException) {
            System.err.println("Test databases are still there: ${cause.message}")
        }
    }

    private fun drop(
        server: String,
        which: (run: String) -> Boolean,
    ) {
        connect(server).use { connection ->
            val names =
                connection.createStatement().executeQuery("select datname from pg_database").use { rows ->
                    generateSequence { if (rows.next()) rows.getString(1) else null }.toList()
                }
            names
                .filter { it.startsWith("${prefix}_") && which(it.removePrefix("${prefix}_").substringBefore("_")) }
                .forEach { name -> connection.createStatement().execute("drop database if exists $name with (force)") }
        }
    }

    private fun urlOf(name: String): String {
        val withoutQuery = server.substringBefore("?")
        val query = server.substringAfter("?", "")
        return withoutQuery.substringBeforeLast("/") + "/" + name + if (query.isEmpty()) "" else "?$query"
    }

    private fun connect(url: String): Connection {
        val address = DatabaseUrl.parse(url)
        return DriverManager.getConnection(address.jdbc, address.user, address.password)
    }

    private const val RADIX = 36
}
