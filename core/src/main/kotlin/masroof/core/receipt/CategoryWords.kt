package masroof.core.receipt

import masroof.core.expense.CategoryCode
import masroof.core.expense.CategoryCode.client_meal
import masroof.core.expense.CategoryCode.equipment
import masroof.core.expense.CategoryCode.fine
import masroof.core.expense.CategoryCode.flight
import masroof.core.expense.CategoryCode.fuel_parking
import masroof.core.expense.CategoryCode.government_fee
import masroof.core.expense.CategoryCode.hotel
import masroof.core.expense.CategoryCode.office
import masroof.core.expense.CategoryCode.phone
import masroof.core.expense.CategoryCode.software
import masroof.core.expense.CategoryCode.taxi
import masroof.core.expense.CategoryCode.training

/** What kind of expense a receipt probably is, when nobody has bought there before: from the name of the shop, then from what was bought. */
object CategoryWords {
    data class Guess(
        val category: CategoryCode,
        val confidence: Int,
        /** From the name; otherwise from the lines. */
        val byName: Boolean,
    )

    private val words: Map<CategoryCode, Set<String>> =
        mapOf(
            hotel to
                "hotel suites suite inn lodge resort hostel room rooms night nights stay فندق اجنحه نزل منتجع غرفه ليله"
                    .split(
                        " ",
                    ).toSet(),
            taxi to
                "taxi cab limo limousine ride trip fare metro tram bus تاكسي ليموزين اجره الرحله مترو حافله".split(" ").toSet(),
            fuel_parking to
                "fuel petrol petroleum diesel gasoline adnoc enoc eppco emarat parking salik toll mawaqif وقود بنزين ديزل مواقف محطه سالك"
                    .split(" ")
                    .toSet(),
            flight to
                "airline airlines airways flight airfare boarding baggage طيران رحله جويه امتعه".split(" ").toSet(),
            software to
                "hosting cloud software subscription saas domain server licence license app storage استضافه برنامج اشتراك"
                    .split(
                        " ",
                    ).toSet(),
            office to
                "stationery stationary paper pens print printing toner cartridge copy copies قرطاسيه مكتبه ورق اقلام طباعه"
                    .split(
                        " ",
                    ).toSet(),
            equipment to
                (
                    "laptop monitor electronics computer computers keyboard mouse headset dock charger cable printer phone " +
                        "حاسوب شاشه الكترونيات كمبيوتر طابعه سماعه"
                ).split(" ").toSet(),
            phone to "telecom mobile recharge sim internet broadband etisalat du اتصالات انترنت شحن".split(" ").toSet(),
            training to "course training workshop conference academy seminar دوره تدريب ورشه موتمر".split(" ").toSet(),
            government_fee to
                "visa typing amer tasheel government ministry municipality immigration تاشيره تسهيل بلديه وزاره"
                    .split(" ")
                    .toSet(),
            fine to "fine violation radar مخالفه مخالفات".split(" ").toSet(),
            client_meal to
                (
                    "restaurant cafe coffee cafeteria kitchen grill bakery bistro diner eatery roastery roast karak tea " +
                        "lunch dinner breakfast burger pizza biryani mandi مطعم مقهي كافيه قهوه كافتيريا مطبخ مشاوي مخبز كرك شاي مندي"
                ).split(" ").toSet(),
        )

    /** A meal can also be one on a trip or one of the team, so its name alone says less. */
    private val vague = setOf(client_meal)

    fun guess(
        merchant: String?,
        lines: List<String>,
    ): Guess? {
        val name = merchant?.let(Letters::words).orEmpty()
        found(name)?.let { return Guess(it, if (it in vague) 70 else 82, byName = true) }
        val bought = lines.flatMap(Letters::words)
        return found(bought)?.let { Guess(it, if (it in vague) 55 else 66, byName = false) }
    }

    /** The category with the most words. Equal numbers: the first one in the list, which has the clearer words. */
    private fun found(read: List<String>): CategoryCode? {
        val hits = words.mapValues { (_, known) -> read.count { it in known || it.removePrefix("ال") in known } }
        return hits.maxBy { it.value }.takeIf { it.value > 0 }?.key
    }
}
