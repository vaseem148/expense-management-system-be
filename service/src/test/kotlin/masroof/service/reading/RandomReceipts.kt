package masroof.service.reading

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PaidHow
import masroof.core.receipt.Paper
import masroof.core.receipt.PaperLanguage
import masroof.core.receipt.PrintedCustomer
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedMerchant
import masroof.core.receipt.PrintedPayment
import masroof.core.receipt.PrintedReceipt
import masroof.service.drawing.Shot
import kotlin.random.Random

/** Receipts of shops that do not exist, made up from a number: with the same number always the same receipt. */
internal object RandomReceipts {
    val today = LocalDate(2026, 12, 24)
    const val OWN_NAME = "Seventh Dune Consulting"
    const val OWN_TRN = "100598877600003"

    private class Shop(
        val name: String,
        val nameAr: String,
        val address: String,
        val addressAr: String,
        val goods: List<Goods>,
        val prices: IntRange,
        val trn: Boolean = true,
    )

    private class Goods(
        val en: String,
        val ar: String,
    )

    private val drinks =
        listOf(
            Goods("Karak tea", "شاي كرك"),
            Goods("Spanish latte", "لاتيه اسباني"),
            Goods("Flat white", "فلات وايت"),
            Goods("Date cake", "كيك تمر"),
            Goods("Cheese croissant", "كرواسون جبن"),
            Goods("Mineral water", "مياه معدنية"),
            Goods("Fresh lemon mint", "ليمون بالنعناع"),
        )
    private val dishes =
        listOf(
            Goods("Chicken biryani", "برياني دجاج"),
            Goods("Mixed grill platter", "مشاوي مشكلة"),
            Goods("Hummus", "حمص"),
            Goods("Lamb machboos", "مجبوس لحم"),
            Goods("Fattoush salad", "سلطة فتوش"),
            Goods("Grilled hammour", "هامور مشوي"),
            Goods("Kunafa", "كنافة"),
            Goods("Sparkling water", "مياه غازية"),
        )
    private val office =
        listOf(
            Goods("A4 paper 80g, 5 reams", "ورق A4 خمس رزم"),
            Goods("Blue pens box", "علبة أقلام زرقاء"),
            Goods("Stapler", "دباسة"),
            Goods("Lever arch file", "ملف حفظ"),
            Goods("Toner cartridge", "خرطوشة حبر"),
            Goods("Sticky notes", "ملاحظات لاصقة"),
        )
    private val devices =
        listOf(
            Goods("USB-C dock", "قاعدة توصيل"),
            Goods("Wireless mouse", "فأرة لاسلكية"),
            Goods("Monitor 27 inch", "شاشة 27 بوصة"),
            Goods("HDMI cable 2 m", "كابل اتش دي 2 متر"),
            Goods("Headset", "سماعة رأس"),
        )
    private val rooms =
        listOf(
            Goods("Deluxe room", "غرفة ديلوكس"),
            Goods("Standard room", "غرفة عادية"),
            Goods("Laundry", "غسيل ملابس"),
            Goods("Breakfast", "فطور"),
        )
    private val rides =
        listOf(Goods("Trip fare", "أجرة الرحلة"), Goods("Salik toll", "رسوم سالك"), Goods("Booking fee", "رسوم الحجز"))
    private val fuel = listOf(Goods("Special 95", "خصوصي 95"), Goods("Car wash", "غسيل سيارة"), Goods("Engine oil", "زيت محرك"))

    private val shops =
        listOf(
            Shop("Karak House", "كرك هاوس", "Al Rigga Road, Deira, Dubai", "شارع الرقة، ديرة، دبي", drinks, 300..2800),
            Shop("Bean & Dune", "بين آند ديون", "Alserkal Avenue, Al Quoz, Dubai", "القوز، دبي", drinks, 1200..3800),
            Shop("Marina Roast Coffee", "مارينا روست", "Marina Walk, Dubai Marina", "ممشى المارينا، دبي", drinks, 1400..4200),
            Shop(
                "Al Waha Cafeteria",
                "كافتيريا الواحة",
                "Al Nahda Street, Sharjah",
                "شارع النهضة، الشارقة",
                drinks,
                100..1500,
                trn = false,
            ),
            Shop(
                "Saffron Table Restaurant",
                "مطعم مائدة الزعفران",
                "Al Wasl Road, Jumeirah",
                "شارع الوصل، جميرا",
                dishes,
                2400..14500,
            ),
            Shop("Bait Al Mandi", "بيت المندي", "Muroor Road, Abu Dhabi", "شارع المرور، أبوظبي", dishes, 1800..9900),
            Shop("The Copper Pot", "القدر النحاسي", "City Walk, Dubai", "سيتي ووك، دبي", dishes, 3500..21000),
            Shop("Levant Kitchen LLC", "مطبخ المشرق ذ.م.م", "Business Bay, Dubai", "الخليج التجاري، دبي", dishes, 2200..12000),
            Shop("Dhow Seafood Grill", "مشاوي الداو البحرية", "Al Seef, Bur Dubai", "السيف، بر دبي", dishes, 3900..18000),
            Shop(
                "Al Noor Stationery",
                "مكتبة النور للقرطاسية",
                "Khalid Bin Al Waleed Road",
                "شارع خالد بن الوليد",
                office,
                450..8900,
            ),
            Shop("Paper Lantern Office Supplies", "فانوس الورق", "Al Karama, Dubai", "الكرامة، دبي", office, 600..12000),
            Shop("Deira Print Centre", "مركز ديرة للطباعة", "Naif Road, Deira, Dubai", "شارع نايف، ديرة", office, 500..9500),
            Shop(
                "Gulf Circuit Trading LLC",
                "جلف سيركت للتجارة ذ.م.م",
                "Computer Street, Bur Dubai",
                "شارع الكمبيوتر، بر دبي",
                devices,
                3900..149000,
            ),
            Shop("Pixel Souq", "سوق بكسل", "Dubai Silicon Oasis", "واحة دبي للسيليكون", devices, 2900..99000),
            Shop(
                "Volt & Wire Electronics",
                "فولت آند واير",
                "Sheikh Zayed Road, Dubai",
                "شارع الشيخ زايد، دبي",
                devices,
                4900..119000,
            ),
            Shop("Creekside Suites", "أجنحة الخور", "Port Saeed, Deira, Dubai", "بور سعيد، ديرة، دبي", rooms, 6500..95000),
            Shop("Palm Court Hotel", "فندق نخلة كورت", "Al Barsha 1, Dubai", "البرشاء 1، دبي", rooms, 4500..78000),
            Shop("Hatta Lodge", "نزل حتا", "Hatta, Dubai", "حتا، دبي", rooms, 5500..88000),
            Shop("Falcon Taxi", "تاكسي الصقر", "Dubai", "دبي", rides, 500..9800, trn = false),
            Shop("City Limo Transport", "سيتي ليمو للنقل", "Garhoud, Dubai", "القرهود، دبي", rides, 1200..22000, trn = false),
            Shop(
                "Desert Star Fuel Station",
                "محطة نجمة الصحراء",
                "Emirates Road, Sharjah",
                "شارع الإمارات، الشارقة",
                fuel,
                2500..26000,
            ),
            Shop("Oasis Auto Service", "الواحة لخدمة السيارات", "Ras Al Khor, Dubai", "رأس الخور، دبي", fuel, 3500..45000),
            Shop(
                "Blue Lagoon Travel",
                "بلو لاجون للسفريات",
                "Hamdan Street, Abu Dhabi",
                "شارع حمدان، أبوظبي",
                rides,
                4500..180000,
            ),
            Shop("Corniche Grocery", "بقالة الكورنيش", "Corniche Road, Ajman", "شارع الكورنيش، عجمان", drinks, 100..4900),
        )

    fun receipt(
        seed: Int,
        paper: Paper = Paper.strip,
    ): PrintedReceipt {
        val random = Random(seed * 1_000_003L + 17)
        val shop = shops[random.nextInt(shops.size)]
        val lines =
            shop.goods.shuffled(random).take(random.nextInt(1, minOf(7, shop.goods.size + 1))).map { goods ->
                val quantity = if (random.nextInt(4) == 0) random.nextInt(2, 5) else 1
                val price = random.nextInt(shop.prices.first, shop.prices.last)
                PrintedLine(goods.en, roundedPrice(price, random).toLong() * quantity, goods.ar, quantity)
            }
        val sum = lines.sumOf(PrintedLine::total)
        val hasVat = shop.trn
        val inside = random.nextBoolean()
        val service = if (shop.goods === dishes && random.nextInt(5) == 0) sum / 10 else 0
        val charges = if (service > 0) listOf(PrintedLine("Service charge 10%", service, "رسوم الخدمة 10%")) else emptyList()
        val before = sum + service
        val net = if (inside) (before * 100 + 52) / 105 else before
        val vat = if (inside) before - net else (before * 5 + 50) / 100
        val total = if (hasVat) net + vat else before
        val language =
            when (random.nextInt(20)) {
                in 0..9 -> PaperLanguage.english
                in 10..16 -> PaperLanguage.both
                else -> PaperLanguage.arabic
            }
        return PrintedReceipt(
            merchant =
                PrintedMerchant(
                    name = shop.name,
                    nameAr = shop.nameAr,
                    address = shop.address,
                    addressAr = shop.addressAr,
                    trn = if (hasVat) "100${random.nextLong(100_000_000L, 999_999_999L)}003".padEnd(15, '0') else null,
                    phone = if (random.nextInt(3) > 0) "+971 4 555 0${random.nextInt(100, 199)}" else null,
                ),
            day = today.minus(random.nextInt(0, 75), DateTimeUnit.DAY),
            time = if (random.nextInt(4) > 0) LocalTime(random.nextInt(7, 23), random.nextInt(0, 60)) else null,
            number = numberOf(random),
            kind =
                if (!hasVat) {
                    InvoiceKind.none
                } else if (paper == Paper.page) {
                    InvoiceKind.full
                } else {
                    InvoiceKind.simplified
                },
            lines = lines,
            charges = charges,
            net = if (hasVat && (paper == Paper.page || random.nextInt(4) > 0)) net else null,
            vat = if (hasVat) vat else null,
            total = total,
            payment = paymentOf(random, total),
            customer = if (paper == Paper.page) PrintedCustomer(OWN_NAME, "Al Sufouh, Dubai", OWN_TRN) else null,
            language = language,
            paper = paper,
            look = random.nextInt(),
        )
    }

    private fun roundedPrice(
        price: Int,
        random: Random,
    ): Int =
        when (random.nextInt(4)) {
            0 -> price
            1 -> maxOf(100, price / 100 * 100)
            2 -> maxOf(50, price / 50 * 50)
            else -> maxOf(75, price / 25 * 25)
        }

    private fun numberOf(random: Random): String? =
        when (random.nextInt(6)) {
            0 -> random.nextInt(1_000, 999_999).toString().padStart(6, '0')
            1 -> "INV-${random.nextInt(2024, 2027)}-${random.nextInt(100, 9_999)}"
            2 -> "${('A'..'H').random(random)}${('K'..'T').random(random)}-${random.nextInt(10_000, 99_999)}"
            3 -> random.nextInt(10_000_000, 99_999_999).toString()
            4 -> "${random.nextInt(1, 30)}/${random.nextInt(1_000, 99_999)}"
            else -> null
        }

    private fun paymentOf(
        random: Random,
        total: Long,
    ): PrintedPayment? =
        when (random.nextInt(10)) {
            in 0..3 -> {
                PrintedPayment(
                    PaidHow.card,
                    cardEnding = if (random.nextBoolean()) random.nextInt(1_000, 9_999).toString() else null,
                )
            }

            in 4..7 -> {
                val note = listOf(500L, 1_000L, 5_000L, 10_000L).random(random)
                PrintedPayment(PaidHow.cash, given = (total + note - 1) / note * note)
            }

            else -> {
                null
            }
        }

    /** How the photo was taken: 0 is a careful one, 1 a usual one, 2 one that a person would take again. */
    fun shot(
        seed: Int,
        level: Int,
    ): Shot {
        val random = Random(seed * 7_919L + level)

        fun upTo(
            careful: Double,
            usual: Double,
            bad: Double,
        ) = random.nextDouble() * listOf(careful, usual, bad)[level]
        return Shot(
            seed = seed,
            tilt = upTo(1.5, 5.0, 10.0) * if (random.nextBoolean()) 1 else -1,
            lean = upTo(0.02, 0.06, 0.12) * if (random.nextBoolean()) 1 else -1,
            light = upTo(0.1, 0.3, 0.5),
            shadow = if (random.nextInt(3) < level) upTo(0.1, 0.35, 0.55) else 0.0,
            blur = 0.2 + upTo(0.2, 0.7, 1.5),
            noise = 1.5 + upTo(1.5, 6.0, 15.0),
            folds = if (level == 0) 0 else random.nextInt(0, 1 + level),
            cutOff = if (level == 2 && random.nextInt(3) == 0) random.nextDouble(0.0, 0.05) else 0.0,
        )
    }

    /** The compression of a phone, of a messenger, and of a messenger that sent it twice. */
    fun quality(level: Int): Double = listOf(0.85, 0.7, 0.45)[level]

    fun width(
        seed: Int,
        level: Int,
    ): Int = listOf(1600, 1280, 1000)[level] - (seed * 37 and 127)
}
