package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalTime
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import masroof.core.calendar.Dubai
import masroof.core.calendar.Holidays
import masroof.core.calendar.Ramadan
import masroof.core.expense.CategoryCode
import masroof.core.expense.Grade
import masroof.core.money.Currency
import masroof.core.money.Money
import masroof.core.money.Rates
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PaidHow
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedPayment
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Somebody of the company on the way in another city. */
internal class Trip(
    val member: Member,
    val city: Shops.City,
    val start: LocalDate,
    val nights: Int,
    val occasion: String,
) {
    val end: LocalDate = start.plus(nights, DateTimeUnit.DAY)
    val title: String = "${city.name} $occasion"
}

/** Something that somebody of the company has bought. */
internal class Purchase(
    val member: Member,
    val shop: Shop,
    val at: Instant,
    val bill: Bill,
    val units: Int,
    val attendees: String,
    val purpose: String,
    val byCard: Boolean,
    val inCash: Boolean,
    /** When the receipt was photographed: mostly within the hour, sometimes days later. */
    val capturedAt: Instant,
    val trip: Trip?,
    /** What was put on the card beside what the bill says. */
    val tip: Long = 0,
    /** Nobody finds the receipt until the claim has to go out. */
    val receiptIsLate: Boolean = false,
    /** Nobody ever finds it: the bank reports a payment, and that is all. */
    val receiptIsLost: Boolean = false,
    /** Bought for oneself, with the wrong card. */
    val isPrivate: Boolean = false,
) {
    val day: LocalDate = Dubai.dayOf(at)
    val category: CategoryCode = shop.category
    val key: String = "${member.number} $at ${shop.name}"
}

/** Who buys what on which day. A pure function of the day, so tomorrow does not change yesterday. */
internal class Shopping(
    private val seed: Long,
    private val holidays: Holidays,
    private val rates: Rates,
    private val firstDay: LocalDate,
) {
    /** How often in a month of twenty-one working days. */
    private class Habits(
        val trips: Double,
        val clientMeals: Double,
        val taxis: Double,
        val parking: Double,
        val office: Double,
        val team: Double,
        val fees: Double,
        val training: Double,
        val equipment: Double,
    )

    private val habits =
        mapOf(
            Team.strategy to Habits(0.55, 1.7, 4.4, 0.9, 0.1, 0.05, 0.0, 0.06, 0.04),
            Team.technology to Habits(0.18, 0.3, 1.8, 0.5, 0.2, 0.05, 0.0, 0.09, 0.22),
            Team.operations to Habits(0.08, 0.1, 1.4, 2.6, 1.8, 0.10, 0.3, 0.02, 0.10),
            Team.business to Habits(0.65, 3.0, 4.6, 1.2, 0.2, 0.10, 0.0, 0.05, 0.03),
            Team.people to Habits(0.08, 0.2, 1.2, 0.3, 1.3, 0.90, 1.3, 0.12, 0.05),
            Team.finance to Habits(0.06, 0.1, 1.0, 0.3, 0.4, 0.10, 0.1, 0.08, 0.06),
        )

    /** Which bills come every month, and on which day. */
    private val subscriptions = mapOf(116 to 0, 103 to 1, 104 to 2, 114 to 3)

    fun of(
        member: Member,
        lastDay: LocalDate,
    ): List<Purchase> {
        val trips = trips(member, lastDay)
        return buildList {
            trips.forEach { addAll(onTheWay(it)) }
            var day = firstDay
            while (day <= lastDay) {
                if (trips.none { day in it.start..it.end }) addAll(athome(member, day))
                day = day.plus(1, DateTimeUnit.DAY)
            }
        }.filter { it.day in firstDay..lastDay }
    }

    /** Quiet in summer, everybody on the way in October and November, before the year ends. */
    fun season(day: LocalDate): Double =
        when (day.month.number) {
            7 -> 0.70
            8 -> 0.50
            10 -> 1.30
            11 -> 1.35
            12 -> if (day.day > 20) 0.7 else 1.0
            else -> 1.0
        } * if (day in Ramadan) 0.75 else 1.0

    // ---------------------------------------------------------------- on the way

    private fun trips(
        member: Member,
        lastDay: LocalDate,
    ): List<Trip> {
        val perWeek = habits.getValue(member.team).trips * onTheRoad(member.grade) / 4.35
        val result = mutableListOf<Trip>()
        var monday = firstDay
        while (monday.dayOfWeek != DayOfWeek.MONDAY) monday = monday.plus(1, DateTimeUnit.DAY)
        // Trips that begin soon have their flight already.
        while (monday <= lastDay.plus(21, DateTimeUnit.DAY)) {
            val dice = Dice.of(seed, "trip", member.number, monday)
            if (dice.share() < perWeek * season(monday)) {
                val offset = dice.between(0, 2)
                val start = monday.plus(offset, DateTimeUnit.DAY)
                val nights = dice.between(1, 4 - offset)
                val city =
                    if (member.grade ==
                        Grade.associate
                    ) {
                        dice.one(Shops.cities.take(3))
                    } else {
                        dice.one(Shops.cities + Shops.cities.take(3))
                    }
                val trip = Trip(member, city, start, nights, dice.one(city.occasions))
                val isFree = (0..nights).none { holidays.isClosed(start.plus(it, DateTimeUnit.DAY)) }
                if (isFree) result += trip
            }
            monday = monday.plus(7, DateTimeUnit.DAY)
        }
        return result
    }

    private fun onTheWay(trip: Trip): List<Purchase> =
        buildList {
            val member = trip.member
            val city = trip.city
            val dice = Dice.of(seed, "way", member.number, trip.start)
            val isAbroad = city.hotel.currency != Currency.AED
            val home = dice.one(Shops.taxis)
            if (isAbroad) {
                val bought = workingDay(trip.start.minus(dice.between(4, 12), DateTimeUnit.DAY), back = true)
                val fare = dice.between(city.flight.first, city.flight.last) * 100L * if (member.grade == Grade.partner) 2 else 1
                add(
                    buy(
                        member,
                        Shops.airline,
                        bought,
                        dice.between(9, 17),
                        dice,
                        listOf(PrintedLine("Dubai to ${city.name} and back", fare, "دبي إلى ${city.nameAr} والعودة")),
                        purpose = "Flight for the ${trip.occasion} in ${city.name}",
                        trip = trip,
                    ),
                )
                add(ride(member, home, trip.start, 6, dice, 78..112, "To the airport", trip))
                add(ride(member, home, trip.end, 21, dice, 74..108, "Home from the airport", trip))
            } else {
                add(ride(member, home, trip.start, 7, dice, 238..292, "To ${city.name}", trip))
                add(ride(member, city.taxi, trip.end, 18, dice, 236..288, "Back to Dubai", trip))
            }
            for (index in 0..trip.nights) {
                val day = trip.start.plus(index, DateTimeUnit.DAY)
                if (isAbroad &&
                    dice.chance(75)
                ) {
                    add(ride(member, city.taxi, day, dice.between(9, 18), dice, 28..85, "To the client", trip))
                }
                repeat(if (dice.chance(35)) 2 else 1) { time ->
                    add(meal(member, dice.one(city.tables), day, if (time == 0) 13 else 20, dice, trip))
                }
            }
            add(hotel(trip, dice))
        }

    private fun hotel(
        trip: Trip,
        dice: Dice,
    ): Purchase {
        val shop = trip.city.hotel
        val grade = trip.member.grade
        val factor =
            if (grade == Grade.partner) {
                145
            } else if (grade == Grade.principal) {
                125
            } else {
                100
            }
        // One in ten finds nothing within the limit: a fair is on.
        val rise = if (dice.chance(10)) 145 else 100
        val night = dice.between(trip.city.night.first, trip.city.night.last) * shop.currency.perUnit * factor / 100 * rise / 100
        val room =
            PrintedLine(
                "Room, ${trip.nights} ${if (trip.nights == 1) "night" else "nights"}",
                night * trip.nights,
                null,
                trip.nights,
            )
        val service =
            if (shop.trn ==
                null
            ) {
                emptyList()
            } else {
                listOf(PrintedLine("Service charge 10%", Till.percent(room.total, 10), "رسوم خدمة"))
            }
        val fees =
            if (shop.trn == null) {
                emptyList()
            } else {
                listOf(PrintedLine("City fee", 1_500L * trip.nights, "رسوم المدينة"))
            }
        return buy(
            trip.member,
            shop,
            trip.end,
            11,
            dice,
            listOf(room),
            service,
            fees,
            units = trip.nights,
            purpose = "Hotel for the ${trip.occasion}",
            trip = trip,
        )
    }

    private fun meal(
        member: Member,
        shop: Shop,
        day: LocalDate,
        hour: Int,
        dice: Dice,
        trip: Trip,
    ): Purchase {
        val each = inCurrency(dice.between(if (hour < 16) 38 else 60, if (hour < 16) 82 else 128), shop.currency, day)
        return buy(
            member,
            shop,
            day,
            hour,
            dice,
            Till.order(dice, shop, 1, each),
            purpose =
                if (hour <
                    16
                ) {
                    "Lunch on the trip"
                } else {
                    "Dinner on the trip"
                },
            trip = trip,
        )
    }

    // ---------------------------------------------------------------- in Dubai

    private fun athome(
        member: Member,
        day: LocalDate,
    ): List<Purchase> =
        buildList {
            val habit = habits.getValue(member.team)
            val dice = Dice.of(seed, "day", member.number, day)
            val isClosed = holidays.isClosed(day)
            // Hardly anybody works on a Saturday, but some do.
            val busy = season(day) / 21 * if (isClosed) 0.10 else 1.0

            fun happens(perMonth: Double) = dice.share() < perMonth * busy

            val rides = habit.taxis
            if (happens(rides * 0.7)) {
                val hour = dice.between(8, 11)
                add(ride(member, dice.one(Shops.taxis), day, hour, dice, 21..76, "To the client"))
                if (dice.chance(
                        45,
                    )
                ) {
                    add(
                        ride(member, dice.one(Shops.taxis), day, hour + dice.between(3, 7), dice, 21..76, "Back to the office"),
                    )
                }
            }
            val meals =
                habit.clientMeals *
                    if (member.grade == Grade.associate) {
                        0.3
                    } else if (member.grade == Grade.consultant) {
                        1.0
                    } else {
                        1.5
                    }
            // In Ramadan nobody has lunch with clients; some meet for iftar.
            if (happens(meals * if (day in Ramadan) 0.3 else 1.0)) add(clientMeal(member, day, dice))
            if (happens(habit.parking)) {
                val shop = dice.one(Shops.parking)
                val hours = dice.between(1, 4)
                val lines = shop.goods.take(1).map { PrintedLine(it.name, it.price * hours, it.nameAr, hours) }
                add(buy(member, shop, day, dice.between(9, 18), dice, lines, purpose = "Visit at the client"))
            }
            if (happens(habit.office)) {
                val shop = dice.one(Shops.office)
                add(
                    buy(
                        member,
                        shop,
                        day,
                        dice.between(9, 17),
                        dice,
                        Till.order(dice, shop, 3, dice.between(25, 95) * 100L),
                        purpose = dice.one(officeReasons),
                    ),
                )
            }
            if (!isClosed) {
                if (happens(habit.team)) {
                    val shop = dice.one(Shops.teamPlaces)
                    val people = dice.between(4, 11)
                    add(
                        buy(
                            member,
                            shop,
                            day,
                            dice.between(12, 17),
                            dice,
                            Till.order(
                                dice,
                                shop,
                                people,
                                dice.between(34, 66) * 100L,
                            ),
                            units = people,
                            purpose = dice.one(teamReasons),
                            attendees = "The team",
                        ),
                    )
                }
                if (happens(habit.fees)) {
                    val goods = dice.one(Shops.fees.single().goods)
                    add(
                        buy(
                            member,
                            Shops.fees.single(),
                            day,
                            dice.between(9, 14),
                            dice,
                            listOf(PrintedLine(goods.name, goods.price, goods.nameAr)),
                            purpose = "For a new colleague",
                        ),
                    )
                }
                if (happens(habit.training)) {
                    val goods = dice.one(Shops.training.single().goods)
                    add(
                        buy(
                            member,
                            Shops.training.single(),
                            day,
                            10,
                            dice,
                            listOf(PrintedLine(goods.name, goods.price, goods.nameAr)),
                            purpose = "Agreed in the yearly talk",
                        ),
                    )
                }
                if (happens(habit.equipment)) {
                    val shop = Shops.equipment.single()
                    val goods = if (dice.chance(18)) shop.goods.first() else dice.one(shop.goods.drop(1))
                    val count = if (goods.price < 100_000) dice.between(1, 2) else 1
                    add(
                        buy(
                            member,
                            shop,
                            day,
                            dice.between(10, 18),
                            dice,
                            listOf(PrintedLine(goods.name, goods.price * count, goods.nameAr, count)),
                            purpose = "For the project room",
                        ),
                    )
                }
            }
            if (member.grade >= Grade.principal && day.day == 6 + member.number % 11) {
                val shop = Shops.phone.single()
                val lines = shop.goods.take(if (dice.chance(30)) 2 else 1).map { PrintedLine(it.name, it.price, it.nameAr) }
                add(buy(member, shop, day, 9, dice, lines, purpose = "Company phone"))
            }
            if (isClosed && member.card != null && dice.chance(2)) {
                val shop = dice.one(Shops.teamPlaces + Shops.office.last())
                add(
                    buy(
                        member,
                        shop,
                        day,
                        dice.between(11, 21),
                        dice,
                        Till.order(dice, shop, 1, dice.between(38, 170) * 100L),
                        purpose = "",
                        isPrivate = true,
                    ),
                )
            }
            subscriptions[member.number]?.let { which ->
                if (day.day == 4 + 6 * which) {
                    val shop = Shops.software[which]
                    add(
                        buy(
                            member,
                            shop,
                            day,
                            5,
                            dice,
                            shop.goods.map {
                                PrintedLine(it.name, it.price)
                            },
                            purpose = "Monthly plan of the team",
                            always = true,
                        ),
                    )
                }
            }
        }

    private fun clientMeal(
        member: Member,
        day: LocalDate,
        dice: Dice,
    ): Purchase {
        val shop = dice.one(Shops.clientTables)
        val people = dice.between(2, 5)
        val each = if (dice.chance(12)) dice.between(122, 158) else dice.between(58, 106)
        val evening = day in Ramadan || dice.chance(15)
        val client = dice.one(clients)
        return buy(
            member,
            shop,
            day,
            if (evening) 19 else 13,
            dice,
            Till.order(dice, shop, people, each * 100L),
            units = people,
            attendees = "${dice.one(guests)} of $client" + if (people > 2) " and ${people - 2} more" else "",
            purpose = dice.one(mealReasons),
            mayTip = true,
        )
    }

    private fun ride(
        member: Member,
        shop: Shop,
        day: LocalDate,
        hour: Int,
        dice: Dice,
        dirhams: IntRange,
        purpose: String,
        trip: Trip? = null,
    ): Purchase {
        val step = if (shop.currency == Currency.INR) 1_000 else 50
        val price =
            inCurrency(dice.between(dirhams.first, dirhams.last), shop.currency, day) / step * step +
                if (dice.chance(50)) step / 2 else 0
        return buy(member, shop, day, hour, dice, listOf(PrintedLine("Trip", price, "رحلة")), purpose = purpose, trip = trip)
    }

    // ---------------------------------------------------------------- the till, and what happens with the receipt

    private fun buy(
        member: Member,
        shop: Shop,
        day: LocalDate,
        hour: Int,
        dice: Dice,
        lines: List<PrintedLine>,
        service: List<PrintedLine> = emptyList(),
        withoutVat: List<PrintedLine> = emptyList(),
        units: Int = 1,
        attendees: String = "",
        purpose: String,
        trip: Trip? = null,
        mayTip: Boolean = false,
        always: Boolean = false,
        isPrivate: Boolean = false,
    ): Purchase {
        val time = LocalTime(hour, dice.below(60))
        val at = Dubai.startOf(day) + time.toSecondOfDay().seconds
        val likely =
            when (shop.category) {
                CategoryCode.taxi, CategoryCode.fuel_parking, CategoryCode.travel_meal -> 30
                CategoryCode.government_fee -> 20
                else -> 88
            }
        val byCard = member.card != null && (always || isPrivate || dice.chance(likely))
        val inCash = !byCard && shop.category in cashShops && dice.chance(45)
        val payment =
            PrintedPayment(if (inCash) PaidHow.cash else PaidHow.card, cardEnding = if (byCard) member.card.last4 else null)
        // Now and then the till prints no tax number, or nobody can read it.
        val showsTrn = shop.kind != InvoiceKind.simplified || !dice.chance(5)
        val bill = Till.print(shop, lines, day, time, dice.between(1_000, 98_999), payment, service, withoutVat, showsTrn)
        val tip = if (byCard && mayTip && dice.chance(14)) bill.total.amount / 10 / 100 * 100 else 0
        return Purchase(
            member,
            shop,
            at,
            bill,
            units,
            attendees,
            purpose,
            byCard,
            inCash,
            at + later(dice, always).minutes,
            trip,
            tip,
            receiptIsLate = dice.chance(6),
            receiptIsLost = byCard && !always && dice.chance(3),
            isPrivate = isPrivate,
        )
    }

    /** Minutes until the receipt is photographed. */
    private fun later(
        dice: Dice,
        always: Boolean,
    ): Int =
        when (val luck = if (always) 0 else dice.below(100)) {
            in 0..61 -> 3 + dice.below(45)
            in 62..86 -> 60 * 4 + dice.below(60 * 14)
            in 87..94 -> 60 * 24 * 2 + dice.below(60 * 24 * 2)
            else -> 60 * 24 * (luck - 89) + dice.below(60 * 24 * 6)
        }

    private fun inCurrency(
        dirhams: Int,
        currency: Currency,
        day: LocalDate,
    ): Long {
        if (currency == Currency.AED) return dirhams * 100L
        val one = rates.on(day, currency)!!.toAed(Money(currency.perUnit, currency)).amount
        return dirhams * 100L * currency.perUnit / one.coerceAtLeast(1)
    }

    fun workingDay(
        from: LocalDate,
        back: Boolean = false,
    ): LocalDate {
        var day = from
        while (holidays.isClosed(day)) day = if (back) day.minus(1, DateTimeUnit.DAY) else day.plus(1, DateTimeUnit.DAY)
        return day
    }

    private fun onTheRoad(grade: Grade): Double =
        when (grade) {
            Grade.associate -> 0.5
            Grade.consultant -> 1.0
            Grade.principal -> 1.3
            Grade.partner -> 1.2
        }

    private companion object {
        val cashShops = setOf(CategoryCode.taxi, CategoryCode.travel_meal, CategoryCode.fuel_parking)
        val clients =
            listOf(
                "Marsa Logistics",
                "Oryx Retail Group",
                "Gulf Harbour Bank",
                "Nakhla Foods",
                "Siraj Energy",
                "Bayt Developments",
                "Falak Insurance",
            )
        val guests =
            listOf(
                "Ahmed Saleh",
                "Rebecca Hall",
                "Youssef Amin",
                "Deepa Menon",
                "Laura Conti",
                "Hassan Al Ali",
                "Mark Jensen",
                "Lina Shaheen",
            )
        val mealReasons =
            listOf(
                "Talked about the next phase",
                "Closing of the project",
                "First meeting with the new team",
                "Review of the offer",
                "Planning of the quarter",
            )
        val officeReasons = listOf("Workshop material", "For the office", "Material for the client day", "Stock for the kitchen")
        val teamReasons =
            listOf("Farewell of a colleague", "Birthday in the team", "Lunch after the release", "Welcome of the new colleagues")
    }
}
