package masroof.devdb

import java.nio.file.Path
import java.util.concurrent.CountDownLatch

/** `./gradlew :devdb:run`: PostgreSQL on port 55017 until Ctrl+C. */
fun main() {
    val folder = Path.of(".pgdata").toAbsolutePath()
    val database = EmbeddedDatabase.development(folder)
    val stopped = CountDownLatch(1)
    Runtime.getRuntime().addShutdownHook(
        Thread {
            database.close()
            stopped.countDown()
        },
    )
    println("PostgreSQL is ready: ${EmbeddedDatabase.urlOf(database, EmbeddedDatabase.NAME)}")
    println("Data folder: $folder. Stop it with Ctrl+C.")
    stopped.await()
}
