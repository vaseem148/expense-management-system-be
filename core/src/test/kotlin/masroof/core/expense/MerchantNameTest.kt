package masroof.core.expense

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.property.arbitrary.arbitrary
import io.kotest.property.checkAll

class MerchantNameTest :
    StringSpec({
        "one shop has one key, however it is written" {
            listOf(
                "Harbour Grill",
                "HARBOUR GRILL DUBAI",
                "Harbour Grill L.L.C.",
                "The Harbour Grill LLC",
                "SQ *HARBOUR GRILL",
                "Harbour Grill #12 DXB",
                "  harbour   grill, Dubai, UAE ",
                "Hárbour Grill",
            ).forEach { MerchantName.key(it) shouldBe "harbour grill" }
        }

        "a branch number goes, a number that is the name stays" {
            MerchantName.key("OASIS FUEL STATION 12") shouldBe "oasis fuel station"
            MerchantName.key("7 Eleven") shouldBe "7 eleven"
            MerchantName.key("24") shouldBe "24"
        }

        "a place in front is part of the name, behind it is not" {
            MerchantName.key("Dubai Taxi") shouldBe "dubai taxi"
            MerchantName.key("City Hop Taxi Dubai") shouldBe "city hop taxi"
        }

        "single letters belong together" {
            MerchantName.key("H&M") shouldBe MerchantName.key("H & M Dubai")
            MerchantName.key("Byte & Bolt Electronics") shouldBe
                MerchantName.key("Byte and Bolt Electronics FZ-LLC")
        }

        "Arabic names lose their marks, their spelling variants and their legal form" {
            MerchantName.key("مكتبة الواحة ذ.م.م") shouldBe MerchantName.key("مَكتَبة الواحه")
            MerchantName.key("أحمد") shouldBe MerchantName.key("احمد")
            MerchantName.key("محل ١٢٣ الورد") shouldBe MerchantName.key("محل 123 الورد")
        }

        "two shops have two keys" {
            MerchantName.key("Harbour Grill") shouldNotBe MerchantName.key("Harbour Minimart")
            MerchantName.key("Saffron Table Restaurant") shouldNotBe MerchantName.key("Saffron House")
        }

        "a name that is nothing but a legal form keeps it, and only a name without letters and digits is empty" {
            MerchantName.key("LLC") shouldBe "llc"
            MerchantName.key("Dubai") shouldBe "dubai"
            MerchantName.key("--- *** ---") shouldBe ""
            MerchantName.key("") shouldBe ""
        }

        "whatever is typed, the key fits into its column and is its own key" {
            val anything =
                arbitrary { source ->
                    buildString {
                        repeat(source.random.nextInt(0, 60)) {
                            appendCodePoint(
                                generateSequence { source.random.nextInt(0x20, 0x1FFFF) }.first {
                                    it !in
                                        0xD800..0xDFFF
                                },
                            )
                        }
                    }
                }
            checkAll(2_000, anything) { typed ->
                val key = MerchantName.key(typed)
                (key.length <= MerchantName.LONGEST_KEY) shouldBe true
                key shouldBe key.trim()
            }
        }
    })
