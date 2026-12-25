package masroof.service.http

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpHeaders
import masroof.core.expense.Role
import masroof.service.TestClock
import masroof.service.TestDatabase
import masroof.service.api.ProblemCode
import masroof.service.service
import kotlin.time.Duration.Companion.seconds

class RushTest :
    StringSpec({
        "so many in a minute and not one more, each on their own" {
            val clock = TestClock()
            val rush = Rush(clock)
            clock.advance(20.seconds)
            repeat(3) { rush.count("karim", 3) }
            val refused = shouldThrow<ProblemException> { rush.count("karim", 3) }
            refused.code shouldBe ProblemCode.too_many_requests
            refused.details?.seconds shouldBe 40
            rush.count("sara", 3)
            clock.advance(40.seconds)
            rush.count("karim", 3)
        }

        "nobody changes things faster than a person can, but may go on looking" {
            TestDatabase.create().use { store ->
                service(store) {
                    val karim = visitor(Role.employee)
                    repeat(Rush.CHANGES_OF_A_PERSON) { karim.post("/claims", "{}").problem.code shouldBe ProblemCode.invalid }
                    val refused = karim.post("/claims", "{}")
                    refused.problem.code shouldBe ProblemCode.too_many_requests
                    refused.headers[HttpHeaders.RetryAfter] shouldBe "60"
                    karim.get("/me").status shouldBe 200
                    visitor(Role.employee).post("/claims", "{}").problem.code shouldBe ProblemCode.invalid
                }
            }
        }
    })
