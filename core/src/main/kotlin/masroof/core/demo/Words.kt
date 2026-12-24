package masroof.core.demo

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateRange
import masroof.core.expense.CategoryCode
import masroof.core.rule.FindingCode

/** What the people of the demo write. English, like everything that somebody types into the demo. */
internal object Words {
    fun title(
        category: CategoryCode?,
        days: LocalDateRange,
    ): String {
        val what =
            when (category) {
                CategoryCode.client_meal -> "Client meetings"
                CategoryCode.taxi, CategoryCode.fuel_parking -> "Client visits"
                CategoryCode.software -> "Subscriptions"
                CategoryCode.office -> "Office supplies"
                CategoryCode.equipment -> "Equipment"
                CategoryCode.phone -> "Phone"
                CategoryCode.training -> "Training"
                CategoryCode.team_event -> "Team events"
                CategoryCode.government_fee -> "Visas and permits"
                else -> "Expenses"
            }
        val from = days.start
        val to = days.endInclusive
        val first = if (from.month == to.month) "${from.day}" else "${from.day} ${short(from)}"
        return if (from == to) "$what, ${to.day} ${short(to)}" else "$what, $first to ${to.day} ${short(to)}"
    }

    private fun short(day: LocalDate): String =
        day.month.name
            .take(3)
            .lowercase()
            .replaceFirstChar(Char::uppercase)

    /** Why it was all right, for a warning of this kind. */
    fun reason(
        code: FindingCode,
        category: CategoryCode?,
        dice: Dice,
    ): String =
        dice.one(
            when (code) {
                FindingCode.over_limit -> {
                    overLimit[category] ?: listOf("Agreed with the head of the department before.")
                }

                FindingCode.too_old -> {
                    listOf("The receipt was still in the bag of the trip.", "I was on leave and found it now.")
                }

                FindingCode.duplicate_receipt -> {
                    listOf(
                        "Two rides on one day, there and back.",
                        "Two different purchases at the same price.",
                    )
                }

                FindingCode.split_purchase -> {
                    listOf(
                        "Two things for two projects, bought one after the other.",
                        "The second one was only needed a day later.",
                    )
                }

                else -> {
                    listOf("Agreed with the head of the department before.")
                }
            },
        )

    private val overLimit =
        mapOf(
            CategoryCode.hotel to
                listOf(
                    "A trade fair was on, nothing cheaper within half an hour of the client.",
                    "The client asked us to stay in the same hotel.",
                    "Booked two days before, the cheaper rooms were gone.",
                ),
            CategoryCode.client_meal to
                listOf(
                    "The client chose the place.",
                    "The client brought two more people.",
                    "Dinner for the closing of the project.",
                ),
            CategoryCode.travel_meal to
                listOf("Two meals and a late arrival on one day.", "The only place that was open near the client."),
            CategoryCode.taxi to listOf("Three client sites on one day.", "The client's office is outside of the city."),
            CategoryCode.equipment to
                listOf("The price was agreed with the head of the department.", "The old one broke during a delivery."),
        )

    /** What a manager asks, and what the owner answers. */
    fun question(
        code: FindingCode?,
        category: CategoryCode?,
        dice: Dice,
    ): Pair<String, String> =
        dice.one(
            when {
                code == FindingCode.over_limit && category == CategoryCode.client_meal -> aboutTheTable
                code == FindingCode.over_limit -> aboutTheLimit
                category == CategoryCode.client_meal || category == CategoryCode.team_event -> aboutTheTable
                else -> aboutAnything
            },
        )

    private val aboutTheTable =
        listOf(
            "Who was at the table?" to "Two people of the client and the project lead, I have added them.",
            "Which project was the dinner for?" to "For the renewal with the client, it is in the purpose now.",
        )
    private val aboutTheLimit =
        listOf(
            "Why did this cost more than the limit? One sentence is enough." to "There was a trade fair, I have added it.",
            "Was there no cheaper room?" to "Not within half an hour of the client, I have checked again.",
        )
    private val aboutAnything =
        listOf(
            "Which project was this for?" to "For the client visit of that week, it is in the purpose now.",
            "Please say what the two taxis were for." to "There and back, the client site is in Jebel Ali.",
            "The purpose is missing for one line." to "Added, thank you.",
        )

    val rejections =
        listOf(
            "This was already paid by the client, so we cannot pay it again.",
            "Private part of the trip. Please take it up with me if I got it wrong.",
            "This belongs to the budget of another project. Please talk to me first.",
        )

    /** Why finance reclaims the VAT of something that could be private. */
    val reclaims =
        listOf(
            "Client visit, it stands in the calendar.",
            "Company number, used for business only.",
            "Visit at the client on a working day.",
        )
    val refusals = listOf("Private use cannot be ruled out.", "No client visit on that day.")

    val privateNotes =
        listOf("Wrong card, sorry.", "This was private, please keep it back.", "I took the wrong card out of my wallet.")
}
