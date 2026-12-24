package masroof.service

import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import masroof.service.db.Store
import org.slf4j.LoggerFactory
import kotlin.system.exitProcess

fun main() {
    val log = LoggerFactory.getLogger("masroof")
    val config =
        when (val result = Config.read(Config.environment())) {
            is ConfigResult.Ready -> {
                result.config
            }

            is ConfigResult.Refused -> {
                result.problems.forEach { log.error("Setting: {}", it) }
                exitProcess(2)
            }
        }
    log.info("Starting {} {}", AppVersion, config)
    val store = Store.open(config.databaseUrl, config.databasePoolSize)
    val server = embeddedServer(Netty, port = config.port, host = config.host) { masroof(config, store) }
    Runtime.getRuntime().addShutdownHook(
        Thread {
            server.stop(gracePeriodMillis = 1_000, timeoutMillis = 5_000)
            store.close()
        },
    )
    server.start(wait = true)
}
