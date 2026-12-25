package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import masroof.core.LocalText
import masroof.core.calendar.Dubai
import masroof.core.claim.ClaimAction
import masroof.core.claim.PaymentStep
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.core.money.Money
import masroof.core.money.sum
import masroof.core.receipt.InvoiceKind
import masroof.core.receipt.PaidHow
import masroof.core.receipt.PrintedLine
import masroof.core.receipt.PrintedPayment
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * The world of one visitor: a person of the role that was chosen and three colleagues. Every page has something to do from the first moment on: a
 * draft that is almost ready, a claim that came back with a question, a card payment without a receipt, a team that waits, a payment to make.
 */
class SmallWorld(
    private val worldId: Uuid,
    private val role: Role,
    private val now: Instant,
    private val ground: Ground,
) {
    private val today = Dubai.dayOf(now)

    private val manager =
        somebody(
            1,
            "Omar Haddad",
            "عمر حداد",
            "Engagement Manager",
            "مدير مشاريع",
            Team.strategy,
            Grade.principal,
            Role.manager,
            null,
            cardOf(Role.manager, "Strategy travel", "4452", 3_500_000),
        )
    private val employee =
        somebody(
            2,
            "Rana Khalil",
            "رنا خليل",
            "Consultant",
            "مستشارة",
            Team.strategy,
            Grade.consultant,
            Role.employee,
            manager,
            cardOf(Role.employee, "Strategy travel", "4460", 2_500_000),
        )
    private val accountant =
        somebody(
            3,
            "Sofia Marin",
            "صوفيا مارين",
            "Accountant",
            "محاسبة",
            Team.finance,
            Grade.consultant,
            Role.finance,
            manager,
            cardOf(Role.finance, "Finance", "3318", 1_500_000),
        )
    private val administrator =
        somebody(
            4,
            "Adam Reyes",
            "آدم رييس",
            "Systems Administrator",
            "مسؤول الأنظمة",
            Team.finance,
            Grade.consultant,
            Role.admin,
            manager,
            cardOf(Role.admin, "Cloud services", "8071", 1_500_000),
        )
    private val team = listOf(employee, manager, accountant, administrator)

    /** Nobody approves or pays the own claim, so a visitor in finance has somebody next to them. */
    private val head =
        somebody(
            5,
            "Huda Nasser",
            "هدى ناصر",
            "Head of Finance",
            "رئيسة الشؤون المالية",
            Team.finance,
            Grade.principal,
            Role.finance,
            null,
            null,
        ).takeIf { role == Role.finance }
    private val people = team + listOfNotNull(head)

    private val me = team.first { it.role == role }

    /** The person as whom the visitor looks around. */
    val visitor: Uuid get() = me.id

    private val bought = people.associateWithTo(LinkedHashMap()) { mutableListOf<Entry>() }
    private val plans = mutableListOf<Plan>()
    private val debts = mutableListOf<Entry>()

    /** A claim, before the rules have looked at it. */
    private class Plan(
        val owner: Member,
        val title: String,
        val entries: List<Entry>,
        val handedIn: Instant?,
        val reason: String,
        val then: Course.() -> Unit,
    )

    fun books(): Books {
        own(me)
        if (me != employee) consultant()
        if (me != manager) head()
        if (me != accountant) finance()
        if (me != administrator) systems()
        lastMonth()

        val ledger = Ledger(ground, now, bought)
        val courses =
            plans.map { plan ->
                val created =
                    plan.entries
                        .first()
                        .purchase.capturedAt + 1.minutes
                val course =
                    Course(
                        plan.owner,
                        plan.title,
                        created,
                        plan.handedIn ?: now,
                        plan.entries,
                        ledger.flow,
                        dice("claim", plan.owner.number, plan.title),
                    )
                plan.entries.forEach { it.course = course }
                course to plan
            }
        for ((course, plan) in courses.sortedBy { (course, _) -> course.plannedAt }) {
            if (plan.handedIn == null) continue
            ledger.handIn(course, plan.handedIn) { _, _ -> plan.reason }
            plan.then(course)
        }
        val private =
            debts.map {
                Debt(
                    it,
                    dice("debt", it.id).id(it.reportedAt),
                    ledger.billed(it),
                    it.reportedAt + 2.hours,
                    Words.privateNotes.first(),
                )
            }
        val batches = batches(courses.map { it.first }, private)
        return Books(
            people = people.map { it.book(since = now - 200.days) },
            cards = people.mapNotNull(Member::cardBook),
            claims = courses.map { (course, _) -> course.book() },
            expenses = ledger.expenses { null },
            payments = ledger.payments(private),
            batches = batches,
            repayments = private.map(Debt::book),
        ).withActivity { dice(*it) }
    }

    // ---------------------------------------------------------------- what the visitor finds in the own hands

    private fun own(me: Member) {
        val month =
            today.month.name
                .lowercase()
                .replaceFirstChar(Char::uppercase)
        val decider = deciderOf(me)
        claim(
            me,
            "$month client meetings",
            listOf(
                buy(
                    me,
                    table(0),
                    at(6, 13, 12),
                    // Not near to what USD 49.00 for the server comes to: the card page would offer this lunch for it.
                    menu(table(0), 0 to 2, 4 to 2, 8 to 2),
                    units = 2,
                    attendees = "Rebecca Hall of Marsa Logistics",
                    purpose = "Review of the offer",
                ),
                buy(me, Shops.taxis[0], at(6, 12, 34), trip(38_00), purpose = "To the client", inCash = true),
                buy(
                    me,
                    table(2),
                    at(3, 13, 5),
                    menu(table(2), 1 to 2, 2 to 1, 7 to 2, 9 to 1),
                    units = 2,
                    attendees = "Youssef Amin of Gulf Harbour Bank",
                    purpose = "First meeting with the new team",
                ),
                buy(me, Shops.parking[0], at(3, 12, 50), parking(3), purpose = "Visit at the client"),
            ),
        )
        claim(
            me,
            "Abu Dhabi site visit",
            listOf(
                buy(me, Shops.taxis[1], at(9, 7, 40), trip(204_00), purpose = "To Abu Dhabi"),
                buy(
                    me,
                    abuDhabi.tables[0],
                    at(9, 13, 20),
                    menu(abuDhabi.tables[0], 0 to 1, 5 to 1),
                    purpose = "Lunch on the trip",
                ),
                buy(
                    me,
                    abuDhabi.hotel,
                    at(8, 10, 45),
                    room(640_00, 1),
                    withoutVat = listOf(PrintedLine("City fee", 15_00, "رسوم المدينة")),
                    purpose = "Hotel for the site visit",
                    byCard = true,
                ),
                buy(me, abuDhabi.taxi, at(8, 17, 5), trip(212_00), purpose = "Back to Dubai"),
                buy(me, abuDhabi.taxi, at(8, 11, 30), trip(34_00), purpose = "Taxi in Abu Dhabi"),
            ),
            handedIn = at(6, 9, 48),
        ) {
            act(
                at(5, 11, 26),
                decider,
                ClaimAction.request_changes,
                "What was the short taxi in Abu Dhabi for? One sentence in the purpose is enough.",
            )
        }
        claim(
            me,
            "Client visits",
            listOf(
                buy(me, Shops.taxis[0], at(4, 9, 25), trip(41_50), purpose = "To the client"),
                buy(me, Shops.taxis[1], at(4, 15, 10), trip(44_00), purpose = "Back to the office"),
                buy(me, Shops.parking[1], at(2, 8, 55), fuel(1), purpose = "Visit at the client on two sites"),
            ),
            handedIn = at(1, 16, 20),
        )
        if (me == employee || me == administrator) riyadh(me)
        claim(
            me,
            "Workshop material",
            listOf(
                buy(
                    me,
                    Shops.office[0],
                    at(11, 10, 40),
                    menu(Shops.office[0], 0 to 2, 1 to 3),
                    purpose = "Workshop with the client",
                ),
                buy(
                    me,
                    Shops.office[1],
                    at(10, 15, 35),
                    menu(Shops.office[1], 0 to 12),
                    purpose = "Workshop with the client",
                    hasTrn = false,
                ),
            ),
            handedIn = at(8, 9, 30),
        ) { act(at(4, 10, 12), decider, ClaimAction.approve) }
        claim(
            me,
            "Closing with Falak Insurance",
            listOf(
                buy(
                    me,
                    table(3),
                    at(14, 13, 0),
                    menu(table(3), 0 to 2, 3 to 3, 5 to 1),
                    units = 3,
                    attendees = "Laura Conti and Mark Jensen of Falak Insurance",
                    purpose = "Closing of the project",
                ),
                buy(me, Shops.taxis[1], at(14, 15, 5), trip(33_50), purpose = "Back to the office"),
            ),
            handedIn = at(12, 14, 2),
        ) { act(at(9, 9, 41), decider, ClaimAction.approve) }
        claim(
            me,
            "Cloud hosting",
            listOf(
                buy(
                    me,
                    Shops.software[0],
                    at(13, 9, 0),
                    listOf(PrintedLine("Team plan, one month", 49_00)),
                    purpose = "Monthly plan of the team",
                    byCard = true,
                ),
            ),
            handedIn = at(12, 14, 10),
        ) {
            act(at(11, 9, 20), decider, ClaimAction.approve)
        }
        claim(
            me,
            "Lunch in the team",
            listOf(
                buy(
                    me,
                    Shops.teamPlaces[0],
                    at(24, 13, 30),
                    menu(Shops.teamPlaces[0], 1 to 2, 3 to 2, 6 to 1),
                    units = 2,
                    purpose = "Lunch after the workshop",
                    attendees = "A colleague of the project",
                ),
            ),
            handedIn = at(23, 10, 5),
        ) {
            act(
                at(22, 9, 15),
                decider,
                ClaimAction.reject,
                "Meals between colleagues are not paid back. Please take it up with me if I got it wrong.",
            )
        }

        // Not in a claim yet.
        buy(
            me,
            Shops.office[2],
            at(2, 17, 40),
            menu(Shops.office[2], 0 to 1, 1 to 2),
            purpose = "Coffee for the project room",
            late = true,
        )
        buy(me, Shops.taxis[0], now - 95.minutes, trip(36_00), purpose = "To the client", captured = 6.minutes)
        // The card: a bill with a tip, two payments without a receipt, one with the wrong card.
        buy(
            me,
            table(4),
            at(2, 13, 25),
            menu(table(4), 1 to 2, 3 to 2),
            units = 2,
            attendees = "Deepa Menon of Nakhla Foods",
            purpose = "Planning of the quarter",
            byCard = true,
            tip = 15_00,
        )
        buy(me, Shops.phone[0], at(7, 9, 0), menu(Shops.phone[0], 0 to 1), byCard = true, lost = true)
        // These two belong to receipts that lie ready to be tried: the lunch and the server. Whoever takes one sees it find its payment.
        buy(me, table(0), sampleDay(2) + 13.hours + 48.minutes, listOf(PrintedLine("Lunch", LUNCH)), byCard = true, lost = true)
        buy(
            me,
            Shops.software[0],
            sampleDay(4) + 9.hours,
            listOf(PrintedLine("Server and storage", SERVER)),
            byCard = true,
            lost = true,
        )
        debts += buy(me, Shops.teamPlaces[1], at(5, 18, 45), menu(Shops.teamPlaces[1], 0 to 1), byCard = true, private = true)
    }

    // ---------------------------------------------------------------- what the colleagues do

    private fun consultant() {
        val me = employee
        claim(
            me,
            "Client visits, two sites",
            listOf(
                buy(me, Shops.taxis[0], at(4, 9, 15), trip(46_50), purpose = "To the client"),
                buy(me, Shops.taxis[0], at(4, 13, 40), trip(39_00), purpose = "To the second site"),
                buy(me, Shops.parking[0], at(3, 10, 5), parking(4), purpose = "Visit at the client"),
            ),
            handedIn = at(2, 9, 12),
        )
        claim(
            me,
            "Dinner with Marsa Logistics",
            listOf(
                buy(
                    me,
                    table(0),
                    at(5, 19, 40),
                    menu(table(0), 1 to 4, 0 to 1, 4 to 2, 7 to 4, 9 to 3),
                    units = 4,
                    attendees = "Rebecca Hall of Marsa Logistics and two more",
                    purpose = "Closing of the project",
                ),
                buy(me, Shops.taxis[1], at(5, 22, 10), trip(52_00), purpose = "Home after the dinner"),
            ),
            handedIn = at(4, 11, 0),
            reason = "The client chose the place and brought two more people.",
        )
        riyadh(me)
        claim(
            me,
            "Course: writing for decisions",
            listOf(
                buy(me, Shops.training[0], at(9, 10, 0), menu(Shops.training[0], 1 to 1), purpose = "Agreed in the yearly talk"),
            ),
            handedIn = at(8, 15, 30),
        ) {
            act(at(6, 9, 55), manager, ClaimAction.approve)
        }
        claim(
            me,
            "Print for the client day",
            listOf(
                buy(
                    me,
                    Shops.office[1],
                    at(13, 14, 15),
                    menu(Shops.office[1], 0 to 20),
                    purpose = "Material for the client day",
                    hasTrn = false,
                ),
            ),
            handedIn = at(12, 9, 40),
        ) {
            act(at(10, 10, 20), manager, ClaimAction.approve)
        }
        buy(
            me,
            table(4),
            at(3, 13, 15),
            menu(table(4), 0 to 2, 4 to 2),
            units = 2,
            attendees = "Hassan Al Ali of Siraj Energy",
            purpose = "Review of the offer",
            byCard = true,
            tip = 10_00,
        )
        buy(me, table(2), at(6, 13, 30), menu(table(2), 0 to 2, 7 to 2), byCard = true, lost = true)
    }

    /** Above the sum from which finance has to look at it too. */
    private fun riyadh(me: Member) {
        val hotel = riyadh.hotel
        claim(
            me,
            "Riyadh workshop",
            listOf(
                buy(
                    me,
                    Shops.airline,
                    at(12, 11, 30),
                    listOf(PrintedLine("Dubai to Riyadh and back", 1_980_00, "دبي إلى الرياض والعودة")),
                    purpose = "Flight for the workshop in Riyadh",
                    byCard = true,
                ),
                buy(me, Shops.taxis[0], at(7, 6, 20), trip(94_00), purpose = "To the airport"),
                buy(me, riyadh.taxi, at(7, 11, 45), trip(62_00), purpose = "To the client"),
                buy(me, riyadh.tables[0], at(7, 13, 30), menu(riyadh.tables[0], 0 to 1, 3 to 1), purpose = "Lunch on the trip"),
                buy(me, riyadh.tables[0], at(6, 13, 15), menu(riyadh.tables[0], 1 to 1, 2 to 1), purpose = "Lunch on the trip"),
                buy(
                    me,
                    hotel,
                    at(3, 10, 10),
                    listOf(PrintedLine("Room, 4 nights", 3_080_00, null, 4)),
                    units = 4,
                    purpose = "Hotel for the workshop",
                ),
                buy(me, Shops.taxis[1], at(3, 21, 30), trip(88_00), purpose = "Home from the airport"),
            ),
            handedIn = at(2, 10, 25),
        ) { if (me.role != Role.finance) act(at(1, 9, 35), manager, ClaimAction.approve) }
    }

    private fun head() {
        val me = manager
        claim(
            me,
            "Talks about the renewal",
            listOf(
                buy(
                    me,
                    table(1),
                    at(5, 13, 15),
                    menu(table(1), 0 to 3, 4 to 2, 8 to 2),
                    units = 3,
                    attendees = "Ahmed Saleh of Oryx Retail Group and one more",
                    purpose = "Talked about the next phase",
                ),
                buy(me, Shops.parking[0], at(5, 12, 55), parking(2), purpose = "Visit at the client"),
            ),
            handedIn = at(2, 15, 45),
        )
        claim(
            me,
            "Doha tender",
            listOf(
                buy(
                    me,
                    doha.hotel,
                    at(6, 9, 50),
                    listOf(PrintedLine("Room, 2 nights", 2_340_00, null, 2)),
                    units = 2,
                    purpose = "Hotel for the tender",
                ),
                buy(me, doha.taxi, at(6, 8, 15), trip(48_00), purpose = "To the client"),
            ),
            handedIn = at(3, 9, 5),
            reason = "The tender was during the trade fair, nothing cheaper near the client.",
        )
        claim(
            me,
            "Lunch with Gulf Harbour Bank",
            listOf(
                buy(
                    me,
                    table(3),
                    at(10, 13, 0),
                    menu(table(3), 1 to 2, 4 to 2),
                    units = 2,
                    attendees = "Lina Shaheen of Gulf Harbour Bank",
                    purpose = "Planning of the quarter",
                ),
            ),
            handedIn = at(9, 16, 0),
        ) {
            act(at(7, 10, 30), accountant, ClaimAction.approve)
        }
        buy(me, Shops.parking[1], at(2, 18, 20), fuel(1), byCard = true, lost = true)
    }

    private fun finance() {
        val me = accountant
        claim(
            me,
            "Folders for the audit",
            listOf(buy(me, Shops.office[0], at(3, 11, 20), menu(Shops.office[0], 0 to 1, 2 to 4), purpose = "For the auditors")),
            handedIn = at(2, 13, 30),
        )
        claim(
            me,
            "Visa renewal",
            listOf(buy(me, Shops.fees[0], at(4, 10, 10), menu(Shops.fees[0], 0 to 1), purpose = "Renewal of the residence visa")),
            handedIn = at(1, 9, 5),
        )
        // Nobody pays the own claim: this one waits for the administrator.
        claim(
            me,
            "Exam in VAT",
            listOf(
                buy(me, Shops.training[0], at(13, 10, 5), menu(Shops.training[0], 2 to 1), purpose = "Agreed in the yearly talk"),
            ),
            handedIn = at(12, 9, 40),
        ) { act(at(9, 10, 20), manager, ClaimAction.approve) }
    }

    private fun systems() {
        val me = administrator
        claim(
            me,
            "Phone and parking",
            listOf(
                buy(me, Shops.phone[0], at(5, 9, 0), menu(Shops.phone[0], 0 to 1), purpose = "Company phone"),
                buy(me, Shops.parking[0], at(4, 14, 25), parking(1), purpose = "Visit at the data centre"),
            ),
            handedIn = at(1, 11, 50),
        )
        claim(
            me,
            "Two screens for the project room",
            listOf(
                buy(
                    me,
                    Shops.equipment[0],
                    at(4, 11, 0),
                    listOf(PrintedLine("Monitor 27 inch", 3_290_00, "شاشة 27 بوصة", 2)),
                    purpose = "For the project room",
                ),
                buy(
                    me,
                    Shops.equipment[0],
                    at(4, 16, 30),
                    listOf(PrintedLine("Monitor arm and dock", 2_860_00, "ذراع شاشة ومحطة توصيل", 2)),
                    purpose = "For the project room",
                ),
            ),
            handedIn = at(3, 10, 15),
            reason = "The arms were ordered in the afternoon, when the desks were measured.",
        )
        claim(
            me,
            "Fuel and parking",
            listOf(
                buy(me, Shops.parking[1], at(9, 8, 10), fuel(1), purpose = "Visit at the data centre"),
                buy(me, Shops.parking[0], at(9, 9, 5), parking(5), purpose = "Visit at the data centre"),
            ),
            handedIn = at(8, 10, 0),
        ) { act(at(6, 10, 5), manager, ClaimAction.approve) }
        claim(
            me,
            "Phone, last month",
            listOf(buy(me, Shops.phone[0], at(15, 9, 0), menu(Shops.phone[0], 0 to 1), purpose = "Company phone")),
            handedIn = at(13, 9, 25),
        ) {
            act(at(11, 11, 10), manager, ClaimAction.approve)
        }
        buy(me, Shops.software[1], at(3, 9, 0), menu(Shops.software[1], 0 to 1), byCard = true, lost = true)
    }

    /** What is over: paid weeks ago. */
    private fun lastMonth() {
        for ((index, person) in team.withIndex()) {
            claim(
                person,
                if (index % 2 == 0) "Client visits, last month" else "Meetings, last month",
                listOf(
                    buy(
                        person,
                        Shops.taxis[index % 2],
                        at(33 + index, 9, 30),
                        trip(35_00L + index * 4_50),
                        purpose = "To the client",
                    ),
                    buy(
                        person,
                        table(index),
                        at(33 + index, 13, 5),
                        menu(table(index), 4 to 2, 5 to 2),
                        units = 2,
                        attendees = "${listOf(
                            "Mark Jensen",
                            "Laura Conti",
                            "Hassan Al Ali",
                            "Deepa Menon",
                        )[index]} of Bayt Developments",
                        purpose = "Review of the offer",
                    ),
                    buy(
                        person,
                        Shops.taxis[index % 2],
                        at(33 + index, 15, 10),
                        trip(37_50L + index * 3_00),
                        purpose = "Back to the office",
                    ),
                ),
                handedIn = at(31, 10, 0) + (index * 25).minutes,
            ) { act(at(29, 9, 30) + (index * 10).minutes, deciderOf(person), ClaimAction.approve) }
        }
        debts += buy(me, Shops.office[2], at(34, 18, 30), menu(Shops.office[2], 1 to 2), byCard = true, private = true)
    }

    // ---------------------------------------------------------------- the money

    /** One payment long ago, and one that is ready. The newest approvals wait for the next. */
    private fun batches(
        courses: List<Course>,
        debts: List<Debt>,
    ): List<DemoBatch> {
        val long = at(26, 10, 20)
        val ready = at(1, 10, 40)
        val waitsSince = at(8, 23, 0)
        return people.partition { it == accountant }.toList().flatMap { owners ->
            // Nobody pays the own claim, so somebody else pays those of the accountant.
            val by = if (owners.first() == accountant) head ?: administrator else accountant
            val mine = courses.filter { it.owner in owners && it.approvedAt != null && it.payable.amount > 0 }
            listOfNotNull(
                batch(mine.filter { it.approvedAt!! < long }, debts, by, long, long + 1.days),
                batch(mine.filter { it.approvedAt!! in long..waitsSince }, emptyList(), by, ready, null),
            )
        }
    }

    private fun batch(
        claims: List<Course>,
        debts: List<Debt>,
        by: Member,
        at: Instant,
        paidAt: Instant?,
    ): DemoBatch? {
        if (claims.isEmpty()) return null
        claims.forEach { it.pay(at, by, PaymentStep.put_into_batch) }
        if (paidAt != null) claims.forEach { it.pay(paidAt, by, PaymentStep.batch_paid) }
        val lines =
            claims.groupBy(Course::owner).toList().sortedBy { (owner, _) -> owner.name.en }.map { (owner, theirs) ->
                val kept = debts.filter { it.entry.owner == owner && it.at < at }
                DemoLine(owner.id, owner.name.en, owner.iban, kept.map(Debt::amount).sum(), theirs.map { it.id to it.payable }) to
                    kept
            }
        val closed = paidAt?.let { DemoStep(by.id, it) }
        val batch =
            DemoBatch(dice("batch", by.number, at).id(at), by.id, at, paidAt?.let(Dubai::dayOf), closed, lines.map { it.first })
        lines.flatMap { it.second }.forEach { it.keptIn = batch }
        return batch
    }

    // ---------------------------------------------------------------- what comes later

    /**
     * A colleague was out on the last working day and hands in what it cost. The things take turns. [owner] is the colleague with the id that they have
     * in this world: it is a later moment than the one at which the world was made.
     */
    fun errand(
        step: Int,
        role: Role,
        owner: Uuid,
    ): Errand {
        val me =
            with(
                team.first { it.role == role },
            ) { Member(number, name, jobTitle, team, grade, role, null, card, owner, managerId, cardId) }
        // Another minute each time, so that nothing looks like the same purchase again.
        val minute = step * 7 % 60
        val (title, entries) =
            when (step % 6) {
                0 -> {
                    "Visit in Jebel Ali" to
                        listOf(
                            buy(
                                me,
                                Shops.taxis[1],
                                at(1, 9, minute),
                                trip(71_50L + step),
                                purpose = "To the client in Jebel Ali",
                            ),
                            buy(me, Shops.taxis[1], at(1, 15, minute), trip(74_00L + step), purpose = "Back to the office"),
                        )
                }

                1 -> {
                    "Offer for Siraj Energy" to
                        listOf(
                            buy(
                                me,
                                table(3),
                                at(1, 13, minute),
                                menu(table(3), 0 to 1, 1 to 1, 3 to 2),
                                units = 2,
                                attendees = "Hassan Al Ali of Siraj Energy",
                                purpose = "Talked about the offer",
                            ),
                        )
                }

                2 -> {
                    "Screens for the delivery room" to
                        listOf(
                            buy(
                                me,
                                Shops.equipment[0],
                                at(1, 11, minute),
                                menu(Shops.equipment[0], 1 to 4, 2 to 1),
                                purpose = "For the four new places in the delivery room",
                            ),
                        )
                }

                3 -> {
                    "Two sites on one day" to
                        listOf(
                            buy(me, Shops.parking[0], at(1, 10, minute), parking(3), purpose = "Visit at the client"),
                            buy(me, Shops.parking[1], at(1, 17, minute), fuel(2), purpose = "Visit at the client on two sites"),
                        )
                }

                4 -> {
                    "Exam fee" to
                        listOf(
                            buy(
                                me,
                                Shops.training[0],
                                at(1, 12, minute),
                                menu(Shops.training[0], 2 to 1),
                                purpose = "Agreed in the yearly talk",
                            ),
                        )
                }

                else -> {
                    "Booklets for the workshop" to
                        listOf(
                            buy(
                                me,
                                Shops.office[1],
                                at(1, 14, minute),
                                menu(Shops.office[1], 0 to 6, 2 to 2),
                                purpose = "Workshop with the client",
                            ),
                        )
                }
            }
        return Errand(title, Ledger(ground, now, mapOf(me to entries)).expenses { null })
    }

    /** The card of the visitor was used a moment ago. */
    fun swipe(step: Int): Swipe {
        val (shop, amount) =
            when (step % 5) {
                0 -> Shops.parking[1] to 145_00L
                1 -> Shops.taxis[1] to 58_50L
                2 -> table(1) to 236_00L
                3 -> Shops.office[2] to 82_00L
                else -> table(4) to 91_00L
            }
        return Swipe(shop.bank, shop.country, Money.aed(amount + step), today)
    }

    class Errand(
        val title: String,
        val expenses: List<DemoExpense>,
    )

    /** `merchant`: as the bank writes it. */
    class Swipe(
        val merchant: String,
        val country: String,
        val amount: Money,
        val day: LocalDate,
    )

    // ---------------------------------------------------------------- how it is put together

    private fun deciderOf(owner: Member): Member = if (owner == manager) accountant else manager

    private fun claim(
        owner: Member,
        title: String,
        entries: List<Entry>,
        handedIn: Instant? = null,
        reason: String = "",
        then: Course.() -> Unit = {},
    ) {
        plans += Plan(owner, title, entries.sortedBy { it.purchase.at }, handedIn, reason, then)
    }

    private fun buy(
        member: Member,
        shop: Shop,
        at: Instant,
        lines: List<PrintedLine>,
        units: Int = 1,
        attendees: String = "",
        purpose: String = "",
        byCard: Boolean = false,
        inCash: Boolean = false,
        withoutVat: List<PrintedLine> = emptyList(),
        tip: Long = 0,
        hasTrn: Boolean = true,
        late: Boolean = false,
        lost: Boolean = false,
        private: Boolean = false,
        captured: Duration = 14.minutes,
    ): Entry {
        val moment = at.toLocalDateTime(Dubai.zone)
        val dice = dice("bought", member.number, shop.name, at)
        val payment =
            PrintedPayment(if (inCash) PaidHow.cash else PaidHow.card, cardEnding = if (byCard) member.card!!.last4 else null)
        val showsTrn = hasTrn || shop.kind == InvoiceKind.full
        val bill =
            Till.print(
                shop,
                lines,
                moment.date,
                moment.time,
                dice.between(1_000, 98_999),
                payment,
                withoutVat = withoutVat,
                showsTrn = showsTrn,
            )
        val purchase =
            Purchase(
                member,
                shop,
                at,
                bill,
                units,
                attendees,
                purpose,
                byCard,
                inCash,
                at + captured,
                null,
                tip,
                receiptIsLate = late,
                receiptIsLost = lost,
                isPrivate = private,
            )
        val currency = bill.total.currency
        val rate = ground.rates.on(moment.date, currency) ?: error("no rate for $currency on ${moment.date}")
        return Entry(purchase, rate, dice, pinnedBy = null).also { bought.getOrPut(member) { mutableListOf() } += it }
    }

    /** `times`: which of the things that the shop sells, and how many of it. */
    private fun menu(
        shop: Shop,
        vararg times: Pair<Int, Int>,
    ): List<PrintedLine> =
        times.map { (which, count) ->
            val goods = shop.goods[which]
            PrintedLine(goods.name, goods.price * count, goods.nameAr.ifEmpty { null }, count)
        }

    private fun table(which: Int) = Shops.clientTables[which]

    private fun trip(price: Long) = listOf(PrintedLine("Trip", price, "رحلة"))

    private fun parking(hours: Int) = menu(Shops.parking[0], 0 to hours)

    private fun fuel(count: Int) = menu(Shops.parking[1], 0 to count)

    private fun room(
        price: Long,
        nights: Int,
    ) = listOf(PrintedLine(if (nights == 1) "Room, 1 night" else "Room, $nights nights", price * nights, "غرفة", nights))

    /** An hour on the working day that is so many working days ago. */
    private fun at(
        daysAgo: Int,
        hour: Int,
        minute: Int,
    ): Instant = Dubai.startOf(workingDay(daysAgo)) + hour.hours + minute.minutes

    /** The day that a sample receipt shows: so many days ago, or the last working day before that. */
    private fun sampleDay(daysAgo: Int): Instant {
        var day = today.minus(daysAgo, DateTimeUnit.DAY)
        while (ground.holidays.isClosed(day)) day = day.minus(1, DateTimeUnit.DAY)
        return Dubai.startOf(day)
    }

    private val workingDays = mutableListOf(today)

    private fun workingDay(daysAgo: Int): LocalDate {
        while (workingDays.size <= daysAgo) {
            var day = workingDays.last().minus(1, DateTimeUnit.DAY)
            while (ground.holidays.isClosed(day)) day = day.minus(1, DateTimeUnit.DAY)
            workingDays += day
        }
        return workingDays[daysAgo]
    }

    private fun dice(vararg about: Any): Dice = Dice.of(worldId.toLongs { high, low -> high xor low }, *about)

    private fun somebody(
        number: Int,
        name: String,
        nameAr: String,
        title: String,
        titleAr: String,
        team: Team,
        grade: Grade,
        role: Role,
        manager: Member?,
        card: Member.Card?,
    ): Member {
        val dice = dice("person", number)
        return Member(
            number,
            LocalText(name, nameAr),
            LocalText(title, titleAr),
            team,
            grade,
            role,
            null,
            card,
            dice.id(now),
            manager?.id,
            dice.id(now),
        )
    }

    /** The visitor holds the card whose number stands on the sample receipts. */
    private fun cardOf(
        holder: Role,
        label: String,
        last4: String,
        limit: Long,
    ) = Member.Card(label, if (holder == role) "4821" else last4, limit)

    private companion object {
        /** What two of the sample receipts come to, in fils and in cents. */
        const val LUNCH = 462_00L
        const val SERVER = 49_00L

        val riyadh = Shops.cities.first { it.name == "Riyadh" }
        val abuDhabi = Shops.cities.first { it.name == "Abu Dhabi" }
        val doha = Shops.cities.first { it.name == "Doha" }
    }
}
