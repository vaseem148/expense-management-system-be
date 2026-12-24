package masroof.devdb

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres
import java.nio.file.Path

/** Starts PostgreSQL from a jar: nothing has to be installed, and the service on port 5432 is left alone. */
object EmbeddedDatabase {
    const val DEV_PORT = 55017
    const val NAME = "masroof"

    /** The development database. Its data stays in [folder], so it survives a restart of the computer. */
    fun development(folder: Path): EmbeddedPostgres =
        EmbeddedPostgres
            .builder()
            .setPort(DEV_PORT)
            .setDataDirectory(folder)
            .setCleanDataDirectory(false)
            .setServerConfig("shared_buffers", "64MB")
            .setServerConfig("synchronous_commit", "off")
            .start()
            .also { it.createIfMissing(NAME) }

    /** A database for one test run on a free port. It forgets everything, so it does not have to wait for the disk. */
    fun forTests(): EmbeddedPostgres =
        EmbeddedPostgres
            .builder()
            .setServerConfig("shared_buffers", "32MB")
            .setServerConfig("max_connections", "60")
            .setServerConfig("fsync", "off")
            .setServerConfig("synchronous_commit", "off")
            .setServerConfig("full_page_writes", "off")
            .start()

    fun urlOf(
        database: EmbeddedPostgres,
        name: String,
    ): String = "postgresql://postgres:postgres@localhost:${database.port}/$name"

    private fun EmbeddedPostgres.createIfMissing(name: String) {
        postgresDatabase.connection.use { connection ->
            val exists =
                connection.prepareStatement("select 1 from pg_database where datname = ?").use { query ->
                    query.setString(1, name)
                    query.executeQuery().use { it.next() }
                }
            if (!exists) connection.createStatement().use { it.execute("create database $name") }
        }
    }
}
