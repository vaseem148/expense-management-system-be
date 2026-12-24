package masroof.core.demo

import masroof.core.expense.CategoryCode
import masroof.core.money.Currency
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.Paper

private const val VAT_REGISTERED = "100"

/** Where the people of the demo company spend money. The names, the numbers and the prices are made up. */
internal object Shops {
    private fun goods(vararg all: Triple<String, String, Int>): List<Goods> =
        all.map { (name, ar, dirhams) ->
            Goods(
                name,
                ar,
                dirhams * 100L,
            )
        }

    private fun trn(middle: String): String = VAT_REGISTERED + middle + "00003"

    private val plates =
        goods(
            Triple("Saffron chicken with rice", "دجاج بالزعفران مع الأرز", 62),
            Triple("Grilled sea bream", "سمك دنيس مشوي", 88),
            Triple("Lamb ouzi", "أوزي لحم", 79),
            Triple("Mixed grill", "مشاوي مشكلة", 84),
            Triple("Fattoush", "فتوش", 28),
            Triple("Hummus with meat", "حمص باللحم", 34),
            Triple("Lentil soup", "شوربة عدس", 22),
            Triple("Fresh lemon with mint", "ليمون بالنعناع", 19),
            Triple("Sparkling water", "مياه غازية", 16),
            Triple("Umm Ali", "أم علي", 29),
        )

    private val light =
        goods(
            Triple("Club sandwich", "ساندويتش كلوب", 42),
            Triple("Caesar salad with chicken", "سلطة سيزر بالدجاج", 46),
            Triple("Shakshuka", "شكشوكة", 38),
            Triple("Flat white", "فلات وايت", 21),
            Triple("Spanish latte", "سبانش لاتيه", 24),
            Triple("Orange juice", "عصير برتقال", 22),
            Triple("Date cake", "كيك التمر", 27),
            Triple("Still water", "مياه", 9),
        )

    val clientTables =
        listOf(
            Shop(
                "Saffron Table Restaurant",
                "مطعم مائدة الزعفران",
                "SAFFRON TABLE REST DUBAI",
                CategoryCode.client_meal,
                "Al Wasl Road, Jumeirah, Dubai",
                "شارع الوصل، جميرا، دبي",
                "100287451900003",
                plates,
                prefix = "ST-",
            ),
            Shop(
                "Harbour Grill",
                "هاربور جريل",
                "HARBOUR GRILL DUBAI",
                CategoryCode.client_meal,
                "Al Seef Street, Bur Dubai",
                "شارع السيف، بر دبي",
                trn("3184726"),
                plates,
                prefix = "HG",
            ),
            Shop(
                "Lantern Court",
                "ساحة الفوانيس",
                "LANTERN COURT DIFC",
                CategoryCode.client_meal,
                "Sheikh Zayed Road, Trade Centre, Dubai",
                "شارع الشيخ زايد، المركز التجاري، دبي",
                trn("5520913"),
                plates,
                prefix = "LC-",
            ),
            Shop(
                "Cedar and Lime Kitchen",
                "مطبخ الأرز والليمون",
                "SQ *CEDAR AND LIME",
                CategoryCode.client_meal,
                "Marasi Drive, Business Bay, Dubai",
                "مراسي درايف، الخليج التجاري، دبي",
                trn("4471902"),
                light,
                prefix = "CL",
            ),
            Shop(
                "Blue Abra Cafe",
                "مقهى العبرة الزرقاء",
                "BLUE ABRA CAFE DUBAI",
                CategoryCode.client_meal,
                "Baniyas Road, Deira, Dubai",
                "شارع بني ياس، ديرة، دبي",
                trn("7038851"),
                light,
            ),
        )

    private val rides = goods(Triple("Trip", "رحلة", 1))

    val taxis =
        listOf(
            Shop("City Hop Taxi", "سيتي هوب تاكسي", "CITY HOP TAXI DUBAI", CategoryCode.taxi, "Dubai", "دبي", null, rides),
            Shop("Desert Line Taxi", "تاكسي خط الصحراء", "DESERT LINE TAXI", CategoryCode.taxi, "Dubai", "دبي", null, rides),
        )

    val parking =
        listOf(
            Shop(
                "Creek Tower Parking",
                "مواقف برج الخور",
                "CREEK TOWER PARKING",
                CategoryCode.fuel_parking,
                "Baniyas Road, Deira, Dubai",
                "شارع بني ياس، ديرة، دبي",
                "100775310200003",
                goods(Triple("Parking, one hour", "موقف، ساعة واحدة", 15)),
                prefix = "P",
            ),
            Shop(
                "Oasis Fuel Station",
                "محطة وقود الواحة",
                "OASIS FUEL STATION 12",
                CategoryCode.fuel_parking,
                "Umm Suqeim Street, Al Barsha, Dubai",
                "شارع أم سقيم، البرشاء، دبي",
                trn("6129034"),
                goods(Triple("Special 95, 10 litres", "خصوصي 95، 10 لترات", 29), Triple("Car wash", "غسيل سيارة", 35)),
                prefix = "OF-",
            ),
        )

    val office =
        listOf(
            Shop(
                "Paperline Stationery",
                "بيبرلاين للقرطاسية",
                "PAPERLINE STATIONERY",
                CategoryCode.office,
                "Khalid Bin Al Waleed Road, Bur Dubai",
                "شارع خالد بن الوليد، بر دبي",
                trn("2291840"),
                goods(
                    Triple("Copy paper A4, box", "ورق تصوير A4، صندوق", 78),
                    Triple("Whiteboard markers, set", "أقلام سبورة، طقم", 32),
                    Triple("Notebooks, pack of 10", "دفاتر، عبوة 10", 55),
                    Triple("Folders, pack of 20", "ملفات، عبوة 20", 39),
                    Triple("Sticky notes", "ملاحظات لاصقة", 14),
                ),
                prefix = "PL",
            ),
            Shop(
                "Palm Print Studio",
                "استوديو بالم برنت",
                "PALM PRINT STUDIO",
                CategoryCode.office,
                "Al Quoz Industrial Area 3, Dubai",
                "القوز الصناعية 3، دبي",
                trn("8834071"),
                goods(
                    Triple("Workshop booklets", "كتيبات ورشة العمل", 90),
                    Triple("Business cards, 200", "بطاقات عمل، 200", 105),
                    Triple("Poster A1", "ملصق A1", 45),
                ),
                prefix = "PP-",
            ),
            Shop(
                "Harbour Minimart",
                "ميني مارت هاربور",
                "HARBOUR MINIMART",
                CategoryCode.office,
                "Al Mankhool Road, Bur Dubai",
                "شارع المنخول، بر دبي",
                trn("1947260"),
                goods(
                    Triple("Coffee beans 1 kg", "حبوب قهوة 1 كغ", 64),
                    Triple("Milk, 6 litres", "حليب، 6 لترات", 36),
                    Triple("Water, 12 bottles", "مياه، 12 زجاجة", 18),
                    Triple("Paper towels", "مناديل ورقية", 21),
                ),
            ),
        )

    val equipment =
        listOf(
            Shop(
                "Byte and Bolt Electronics",
                "بايت آند بولت للإلكترونيات",
                "BYTE AND BOLT ELECTR",
                CategoryCode.equipment,
                "Khalid Bin Al Waleed Road, Bur Dubai",
                "شارع خالد بن الوليد، بر دبي",
                "100447712800003",
                goods(
                    Triple("Laptop 14 inch, 32 GB", "حاسوب محمول 14 بوصة", 4999),
                    Triple("Monitor 27 inch", "شاشة 27 بوصة", 1149),
                    Triple("Docking station", "محطة توصيل", 649),
                    Triple("Headset with microphone", "سماعة مع ميكروفون", 319),
                    Triple("Wireless keyboard", "لوحة مفاتيح لاسلكية", 229),
                ),
                kind = InvoiceKind.full,
                paper = Paper.page,
                prefix = "BB-2026-",
            ),
        )

    val phone =
        listOf(
            Shop(
                "Dune Link Telecom",
                "ديون لينك للاتصالات",
                "DUNE LINK TELECOM",
                CategoryCode.phone,
                "Sheikh Zayed Road, Dubai",
                "شارع الشيخ زايد، دبي",
                trn("3390175"),
                goods(
                    Triple("Mobile plan, one month", "باقة الهاتف، شهر واحد", 125),
                    Triple("Roaming package", "باقة التجوال", 99),
                ),
                kind = InvoiceKind.full,
                paper = Paper.page,
                prefix = "DL",
            ),
        )

    val training =
        listOf(
            Shop(
                "Meridian Learning House",
                "دار ميريديان للتعلم",
                "MERIDIAN LEARNING HSE",
                CategoryCode.training,
                "Academic City Road, Dubai",
                "طريق المدينة الأكاديمية، دبي",
                trn("9018264"),
                goods(
                    Triple("Project management, two days", "إدارة المشاريع، يومان", 1850),
                    Triple("Arabic for business, course", "العربية للأعمال، دورة", 1200),
                    Triple("Exam fee", "رسوم الاختبار", 650),
                ),
                kind = InvoiceKind.full,
                paper = Paper.page,
                prefix = "ML-",
            ),
        )

    val teamPlaces =
        listOf(
            Shop(
                "Kite and Kettle",
                "كايت آند كيتل",
                "KITE AND KETTLE",
                CategoryCode.team_event,
                "Jumeirah Beach Road, Dubai",
                "شارع شاطئ جميرا، دبي",
                trn("6402298"),
                light,
                prefix = "KK",
            ),
            Shop(
                "Sidra Gifts",
                "هدايا السدرة",
                "SIDRA GIFTS DUBAI",
                CategoryCode.team_event,
                "Al Fahidi Street, Bur Dubai",
                "شارع الفهيدي، بر دبي",
                trn("5583107"),
                goods(
                    Triple("Gift box with dates", "علبة هدايا بالتمر", 68),
                    Triple("Flowers", "زهور", 95),
                    Triple("Birthday cake", "كعكة عيد ميلاد", 120),
                ),
                prefix = "SG-",
            ),
        )

    val fees =
        listOf(
            Shop(
                "Visa and Permit Counter",
                "شباك التأشيرات والتصاريح",
                "VISA PERMIT COUNTER",
                CategoryCode.government_fee,
                "Dubai",
                "دبي",
                null,
                goods(
                    Triple("Residence visa, renewal", "تجديد تأشيرة الإقامة", 380),
                    Triple("Medical test", "فحص طبي", 260),
                    Triple("Identity card", "بطاقة الهوية", 270),
                ),
            ),
        )

    /** Paid every month with the card, in dollars, from abroad. */
    val software =
        listOf(
            Shop(
                "CloudNest Hosting",
                "",
                "CLOUDNEST HOSTING",
                CategoryCode.software,
                "Harbor Street 14, Portland, USA",
                "",
                null,
                goods(Triple("Team plan, one month", "", 49)),
                currency = Currency.USD,
                country = "US",
                paper = Paper.page,
                prefix = "CN-",
            ),
            Shop(
                "Tidewell Boards",
                "",
                "TIDEWELL.IO BOARDS",
                CategoryCode.software,
                "Quay Lane 3, Dublin, Ireland",
                "",
                null,
                goods(Triple("Business plan, 12 people", "", 144)),
                currency = Currency.USD,
                country = "IE",
                paper = Paper.page,
                prefix = "TW-",
            ),
            Shop(
                "Larkmeet Video",
                "",
                "LARKMEET VIDEO",
                CategoryCode.software,
                "Market Street 220, Denver, USA",
                "",
                null,
                goods(Triple("Meetings, 40 people", "", 320)),
                currency = Currency.USD,
                country = "US",
                paper = Paper.page,
                prefix = "LM",
            ),
            Shop(
                "Quillstack Docs",
                "",
                "QUILLSTACK DOCS",
                CategoryCode.software,
                "Mill Road 8, Leeds, UK",
                "",
                null,
                goods(Triple("Documents, 25 people", "", 95)),
                currency = Currency.USD,
                country = "GB",
                paper = Paper.page,
                prefix = "QS-",
            ),
        )

    val airline =
        Shop(
            "Sky Dhow Airways",
            "طيران سكاي داو",
            "SKY DHOW AIRWAYS",
            CategoryCode.flight,
            "Dubai",
            "دبي",
            null,
            goods(Triple("Return flight", "رحلة ذهاب وعودة", 1)),
            paper = Paper.page,
            prefix = "SD",
        )

    private fun abroad(
        name: String,
        bank: String,
        category: CategoryCode,
        address: String,
        currency: Currency,
        country: String,
        vararg goods: Pair<String, Int>,
        prefix: String = "",
    ) = Shop(
        name,
        "",
        bank,
        category,
        address,
        "",
        null,
        goods.map { (what, price) ->
            Goods(
                what,
                "",
                price.toLong() * currency.perUnit,
            )
        },
        currency,
        country,
        prefix = prefix,
    )

    /** `night`: what a room costs there, in the money of the place. `flight`: the way there and back, in dirhams. */
    internal class City(
        val name: String,
        val nameAr: String,
        val flight: IntRange,
        val night: IntRange,
        val hotel: Shop,
        val tables: List<Shop>,
        val taxi: Shop,
        /** What people do there. */
        val occasions: List<String>,
    )

    val cities =
        listOf(
            City(
                "Riyadh",
                "الرياض",
                980..1_690,
                480..780,
                abroad(
                    "Palm Court Riyadh",
                    "PALM COURT RIYADH",
                    CategoryCode.hotel,
                    "King Fahd Road, Riyadh",
                    Currency.SAR,
                    "SA",
                    "Room" to 1,
                ),
                listOf(
                    abroad(
                        "Najd Terrace",
                        "NAJD TERRACE RIYADH",
                        CategoryCode.travel_meal,
                        "Olaya Street, Riyadh",
                        Currency.SAR,
                        "SA",
                        "Kabsa with chicken" to 48,
                        "Mixed grill" to 72,
                        "Soup" to 18,
                        "Juice" to 16,
                    ),
                    abroad(
                        "Corner Bakehouse",
                        "CORNER BAKEHOUSE RUH",
                        CategoryCode.travel_meal,
                        "Tahlia Street, Riyadh",
                        Currency.SAR,
                        "SA",
                        "Breakfast" to 39,
                        "Coffee" to 17,
                        "Sandwich" to 28,
                    ),
                ),
                abroad("Green Route Taxi", "GREEN ROUTE TAXI RUH", CategoryCode.taxi, "Riyadh", Currency.SAR, "SA", "Trip" to 1),
                listOf("kick-off", "workshop", "client week"),
            ),
            City(
                "Abu Dhabi",
                "أبوظبي",
                0..0,
                420..690,
                Shop(
                    "Creekside Suites",
                    "كريك سايد سويتس",
                    "CREEKSIDE SUITES AUH",
                    CategoryCode.hotel,
                    "Corniche Road, Abu Dhabi",
                    "شارع الكورنيش، أبوظبي",
                    "100518273600003",
                    goods(Triple("Room", "غرفة", 1)),
                    prefix = "CS-",
                ),
                listOf(
                    Shop(
                        "Pearl Quay Kitchen",
                        "مطبخ رصيف اللؤلؤ",
                        "PEARL QUAY KITCHEN",
                        CategoryCode.travel_meal,
                        "Corniche Road, Abu Dhabi",
                        "شارع الكورنيش، أبوظبي",
                        trn("4760319"),
                        light,
                        prefix = "PQ",
                    ),
                ),
                Shop("Island Cabs", "تاكسي الجزيرة", "ISLAND CABS AUH", CategoryCode.taxi, "Abu Dhabi", "أبوظبي", null, rides),
                listOf("site visit", "board meeting", "workshop"),
            ),
            City(
                "Doha",
                "الدوحة",
                890..1_420,
                460..760,
                abroad(
                    "Corniche View Doha",
                    "CORNICHE VIEW DOHA",
                    CategoryCode.hotel,
                    "Al Corniche Street, Doha",
                    Currency.QAR,
                    "QA",
                    "Room" to 1,
                ),
                listOf(
                    abroad(
                        "Dhow Yard",
                        "DHOW YARD DOHA",
                        CategoryCode.travel_meal,
                        "Al Corniche Street, Doha",
                        Currency.QAR,
                        "QA",
                        "Machboos" to 52,
                        "Grilled fish" to 78,
                        "Salad" to 26,
                        "Karak" to 8,
                    ),
                ),
                abroad("Bay Taxi", "BAY TAXI DOHA", CategoryCode.taxi, "Doha", Currency.QAR, "QA", "Trip" to 1),
                listOf("tender", "workshop", "client week"),
            ),
            City(
                "London",
                "لندن",
                2_650..4_100,
                128..176,
                abroad(
                    "Thames Lantern Hotel",
                    "THAMES LANTERN HOTEL",
                    CategoryCode.hotel,
                    "Southwark Street, London",
                    Currency.GBP,
                    "GB",
                    "Room" to 1,
                ),
                listOf(
                    abroad(
                        "Mill Lane Kitchen",
                        "MILL LANE KITCHEN",
                        CategoryCode.travel_meal,
                        "Borough High Street, London",
                        Currency.GBP,
                        "GB",
                        "Pie of the day" to 16,
                        "Fish and chips" to 18,
                        "Tea" to 4,
                        "Soup and bread" to 9,
                    ),
                ),
                abroad("Borough Cabs", "BOROUGH CABS LONDON", CategoryCode.taxi, "London", Currency.GBP, "GB", "Trip" to 1),
                listOf("partner meeting", "conference"),
            ),
            City(
                "Mumbai",
                "مومباي",
                1_250..2_100,
                9_800..15_500,
                abroad(
                    "Gateway Court Hotel",
                    "GATEWAY COURT MUMBAI",
                    CategoryCode.hotel,
                    "Nariman Point, Mumbai",
                    Currency.INR,
                    "IN",
                    "Room" to 1,
                ),
                listOf(
                    abroad(
                        "Banyan Thali House",
                        "BANYAN THALI HOUSE",
                        CategoryCode.travel_meal,
                        "Colaba Causeway, Mumbai",
                        Currency.INR,
                        "IN",
                        "Thali" to 720,
                        "Biryani" to 640,
                        "Lassi" to 190,
                        "Coffee" to 160,
                    ),
                ),
                abroad("Seaface Cabs", "SEAFACE CABS MUMBAI", CategoryCode.taxi, "Mumbai", Currency.INR, "IN", "Trip" to 1),
                listOf("delivery review", "hiring days"),
            ),
            City(
                "Singapore",
                "سنغافورة",
                2_900..4_400,
                205..290,
                abroad(
                    "Orchid Bay Hotel",
                    "ORCHID BAY HOTEL",
                    CategoryCode.hotel,
                    "Beach Road, Singapore",
                    Currency.SGD,
                    "SG",
                    "Room" to 1,
                ),
                listOf(
                    abroad(
                        "Lantern Hawker Hall",
                        "LANTERN HAWKER HALL",
                        CategoryCode.travel_meal,
                        "Beach Road, Singapore",
                        Currency.SGD,
                        "SG",
                        "Chicken rice" to 14,
                        "Laksa" to 16,
                        "Lime juice" to 5,
                        "Satay" to 15,
                    ),
                ),
                abroad("Bay Loop Taxi", "BAY LOOP TAXI SG", CategoryCode.taxi, "Singapore", Currency.SGD, "SG", "Trip" to 1),
                listOf("conference", "partner meeting"),
            ),
        )
}
