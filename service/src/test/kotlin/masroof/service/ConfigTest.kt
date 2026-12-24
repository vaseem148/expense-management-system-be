package masroof.service

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File

class ConfigTest :
    StringSpec({
        "development needs no settings at all" {
            val config = Config.read(emptyMap()).shouldBeInstanceOf<ConfigResult.Ready>().config
            config.port shouldBe 4017
            config.demo shouldBe true
            config.readingMode() shouldBe "rules"
        }

        "a value that cannot be read stops the start instead of meaning the default" {
            val refused =
                Config
                    .read(mapOf("APP_ENV" to "prod", "DEMO" to "yes", "PORT" to "eighty"))
                    .shouldBeInstanceOf<ConfigResult.Refused>()
            refused.problems shouldHaveSize 3
        }

        "production does not start without its secrets" {
            val refused = Config.read(mapOf("APP_ENV" to "production")).shouldBeInstanceOf<ConfigResult.Refused>()
            refused.problems shouldBe listOf("DATABASE_URL is missing", "JWT_SECRET is missing")
        }

        "secrets are not printed" {
            val key = "not-a-real-key"
            val config = Config.read(mapOf("ANTHROPIC_API_KEY" to key)).shouldBeInstanceOf<ConfigResult.Ready>().config
            config.anthropicKey shouldNotBe null
            config.toString() shouldNotContain key
        }

        "every setting is explained in .env.example" {
            val asked = mutableSetOf<String>()
            Config.read(
                object : AbstractMap<String, String>() {
                    override val entries: Set<Map.Entry<String, String>> = emptySet()

                    override fun get(key: String): String? {
                        asked += key
                        return null
                    }
                },
            )
            val explained =
                File("../.env.example").readLines().mapNotNull { Regex("^#? ?([A-Z_]+)=").find(it)?.groupValues?.get(1) }.toSet()
            // Render sets its own address, and the test database is not a setting of the server.
            (asked - "RENDER_EXTERNAL_URL") - explained shouldBe emptySet()
            explained - asked shouldBe setOf("TEST_DATABASE_URL", "LOG_LEVEL")
        }
    })
