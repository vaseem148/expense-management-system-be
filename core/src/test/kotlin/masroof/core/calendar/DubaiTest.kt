package masroof.core.calendar

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlin.time.Instant

class DubaiTest :
    StringSpec({
        "a day begins at eight in the evening UTC" {
            Dubai.dayOf(Instant.parse("2026-12-22T19:59:59Z")) shouldBe LocalDate(2026, 12, 22)
            Dubai.dayOf(Instant.parse("2026-12-22T20:00:00Z")) shouldBe LocalDate(2026, 12, 23)
        }
    })
