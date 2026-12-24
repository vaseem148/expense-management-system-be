package masroof.service

import java.nio.file.Files
import java.nio.file.Path

/** Where the application runs. It decides which settings may be left out. */
enum class Stage { DEVELOPMENT, TEST, PRODUCTION }

enum class StorageKind { FOLDER, DATABASE }

data class FirstAdmin(
    val email: String,
    val password: String,
)

/** Everything that comes from the environment, read once at the start. The names are explained in .env.example. */
data class Config(
    val stage: Stage,
    val host: String,
    val port: Int,
    val databaseUrl: String,
    val databasePoolSize: Int,
    val jwtSecret: String,
    val cookieSecure: Boolean,
    val webOrigins: List<String>,
    val publicUrl: String,
    val trustedProxies: Int,
    val demo: Boolean,
    val storage: StorageKind,
    val storageFolder: String,
    val anthropicKey: String?,
    val claudeModel: String,
    val claudeDailyReads: Int,
    val firstAdmin: FirstAdmin?,
) {
    /** Secrets must never reach a log, not even through a data class that somebody prints. */
    override fun toString(): String = "Config(stage=$stage, port=$port, demo=$demo, storage=$storage, reading=${readingMode()})"

    fun readingMode(): String = if (anthropicKey == null) "rules" else "claude"

    companion object {
        /**
         * Reads the settings or says everything that is wrong with them. A value that cannot be read is never replaced by a
         * default: `DEMO=yes` must stop the start, not quietly mean "no".
         */
        fun read(environment: Map<String, String>): ConfigResult {
            val problems = mutableListOf<String>()
            val source = Settings(environment, problems)

            val stage = source.choice("APP_ENV", Stage.entries, Stage.DEVELOPMENT)
            val production = stage == Stage.PRODUCTION
            val port = source.number("PORT", 4017, 1..65_535)
            val adminEmail = source.text("FIRST_ADMIN_EMAIL")
            val adminPassword = source.text("FIRST_ADMIN_PASSWORD")
            if ((adminEmail == null) != (adminPassword == null)) {
                problems += "FIRST_ADMIN_EMAIL and FIRST_ADMIN_PASSWORD belong together: set both or none"
            }
            val config =
                Config(
                    stage = stage,
                    host = source.text("HOST") ?: "0.0.0.0",
                    port = port,
                    databaseUrl =
                        source.required("DATABASE_URL", production, "postgresql://postgres:postgres@localhost:55017/masroof"),
                    databasePoolSize = source.number("DATABASE_POOL_SIZE", 8, 2..50),
                    jwtSecret = source.secret("JWT_SECRET", production),
                    cookieSecure = source.flag("COOKIE_SECURE", production),
                    webOrigins = source.list("WEB_ORIGINS", listOf("http://localhost:3017")),
                    publicUrl =
                        source.text("PUBLIC_URL") ?: source.text("RENDER_EXTERNAL_URL") ?: "http://localhost:$port",
                    trustedProxies = source.number("TRUSTED_PROXIES", 0, 0..5),
                    demo = source.flag("DEMO", !production),
                    storage = source.choice("STORAGE", StorageKind.entries, StorageKind.FOLDER),
                    storageFolder = source.text("STORAGE_FOLDER") ?: ".files",
                    anthropicKey = source.text("ANTHROPIC_API_KEY"),
                    claudeModel = source.text("CLAUDE_MODEL") ?: "claude-opus-5-6",
                    claudeDailyReads = source.number("CLAUDE_DAILY_READS", 50, 0..100_000),
                    firstAdmin =
                        if (adminEmail != null && adminPassword != null) FirstAdmin(adminEmail, adminPassword) else null,
                )
            return if (problems.isEmpty()) ConfigResult.Ready(config) else ConfigResult.Refused(problems)
        }

        /** Values of a local `.env` file; the real environment wins. Production does not read a file. */
        fun environment(
            file: Path = Path.of(".env"),
            real: Map<String, String> = System.getenv(),
        ): Map<String, String> {
            if (real["APP_ENV"].equals("production", ignoreCase = true) || !Files.isRegularFile(file)) return real
            val fromFile =
                Files
                    .readAllLines(file)
                    .map(String::trim)
                    .filter { it.isNotEmpty() && !it.startsWith("#") && "=" in it }
                    .associate { line -> line.substringBefore("=").trim() to line.substringAfter("=").trim().trim('"') }
            return fromFile + real
        }
    }
}

sealed interface ConfigResult {
    data class Ready(
        val config: Config,
    ) : ConfigResult

    data class Refused(
        val problems: List<String>,
    ) : ConfigResult
}

private class Settings(
    private val environment: Map<String, String>,
    private val problems: MutableList<String>,
) {
    fun text(name: String): String? = environment[name]?.trim()?.takeIf(String::isNotEmpty)

    fun required(
        name: String,
        production: Boolean,
        development: String,
    ): String {
        val value = text(name)
        if (value == null && production) problems += "$name is missing"
        return value ?: development
    }

    fun secret(
        name: String,
        production: Boolean,
    ): String {
        val value = required(name, production, "only-for-development-$name-0123456789abcdef")
        if (value.length < 32) problems += "$name is too short: at least 32 characters"
        return value
    }

    fun flag(
        name: String,
        default: Boolean,
    ): Boolean =
        when (val value = text(name)?.lowercase()) {
            null -> default
            "true" -> true
            "false" -> false
            else -> default.also { problems += "$name must be true or false, not \"$value\"" }
        }

    fun number(
        name: String,
        default: Int,
        range: IntRange,
    ): Int {
        val value = text(name) ?: return default
        val number = value.toIntOrNull()
        if (number == null ||
            number !in range
        ) {
            problems += "$name must be a number from ${range.first} to ${range.last}, not \"$value\""
        }
        return number ?: default
    }

    fun <E : Enum<E>> choice(
        name: String,
        all: List<E>,
        default: E,
    ): E {
        val value = text(name) ?: return default
        val found = all.find { it.name.equals(value, ignoreCase = true) }
        if (found == null) problems += "$name must be one of ${all.joinToString { it.name.lowercase() }}, not \"$value\""
        return found ?: default
    }

    fun list(
        name: String,
        default: List<String>,
    ): List<String> =
        text(name)
            ?.split(",")
            ?.map { it.trim().trimEnd('/') }
            ?.filter(String::isNotEmpty)
            ?: default
}
