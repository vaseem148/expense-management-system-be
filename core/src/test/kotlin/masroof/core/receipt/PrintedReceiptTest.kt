package masroof.core.receipt

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

class PrintedReceiptTest :
    StringSpec({
        "a stored receipt can still be read when fields with defaults were added later" {
            val stored =
                """
                {"merchant":{"name":"Karak House"},"day":"2026-12-23","total":1800,"lines":[{"text":"Karak tea","total":600}]}
                """

            val receipt = Json.decodeFromString<PrintedReceipt>(stored)

            receipt.day shouldBe LocalDate(2026, 12, 23)
            receipt.lines.single().quantity shouldBe 1
            Json.decodeFromString<PrintedReceipt>(Json.encodeToString(receipt)) shouldBe receipt
        }
    })
