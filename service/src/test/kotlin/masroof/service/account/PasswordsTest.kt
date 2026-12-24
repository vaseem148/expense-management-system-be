package masroof.service.account

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldStartWith

class PasswordsTest :
    StringSpec({
        // As little as Argon2 allows: here only the way counts, not the strength.
        val quick = Passwords(PasswordCost(memoryKib = 64, passes = 1))

        "a password matches its own hash and nothing else" {
            val hash = quick.hash("a-long-password-of-hana")
            hash shouldStartWith "\$argon2id\$v=19\$m=64,t=1,p=1\$"
            quick.matches("a-long-password-of-hana", hash) shouldBe true
            quick.matches("a-long-password-of-Hana", hash) shouldBe false
            quick.matches("", hash) shouldBe false
        }

        "the same password never has the same hash twice" {
            quick.hash("same") shouldNotBe quick.hash("same")
        }

        "a hash that another program wrote is understood" {
            // Made with the reference implementation: argon2 somesalt -id -t 2 -k 65536 -p 1, password "password".
            val foreign = "\$argon2id\$v=19\$m=65536,t=2,p=1\$c29tZXNhbHQ\$CTFhFdXPJO1aFaMaO6Mm5c8y7cJHAph8ArZWb2GRPPc"
            quick.matches("password", foreign) shouldBe true
            quick.matches("passwort", foreign) shouldBe false
        }

        "without a hash nothing matches, and it takes as long" {
            val slow = Passwords()
            val hash = slow.hash("somebody")

            suspend fun time(hash: String?): Long {
                val began = System.nanoTime()
                slow.matches("somebody else", hash) shouldBe false
                return System.nanoTime() - began
            }
            time(hash)
            val known = List(7) { time(hash) }.sorted()[3]
            val unknown = List(7) { time(null) }.sorted()[3]
            // Medians on a busy computer: the point is that one is not a thousand times faster.
            (unknown > known / 3) shouldBe true
            slow.matches("somebody", null) shouldBe false
            slow.matches("somebody", "not a hash") shouldBe false
        }

        "an accent is the same however the keyboard makes it" {
            val hash = quick.hash("caf\u00e9-au-lait")
            quick.matches("cafe\u0301-au-lait", hash) shouldBe true
        }
    })
