package masroof.core.demo

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateRange
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import masroof.core.calendar.Dubai
import masroof.core.calendar.Quarter
import masroof.core.claim.ClaimAction
import masroof.core.claim.ClaimState
import masroof.core.claim.PaymentStep
import masroof.core.expense.CategoryCode
import masroof.core.money.sum
import masroof.core.vat.Vat
import masroof.core.vat.VatDecision
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The story of the company up to one moment. */
internal class Telling(
    private val seed: Long,
    private val firstDay: LocalDate,
    private val ground: Ground,
    private val now: Instant,
) {
    private val desk = Desk(ground.holidays)
    private val ledger = Ledger(ground, now, entries())
    private val today = ledger.today
    private val courses: List<Course> = Cast.members.flatMap(::coursesOf)
    private val debts: List<Debt> =
        ledger.reported.values
            .flatten()
            .filter { it.purchase.isPrivate }
            .mapNotNull(::debt)

    fun books(): Books {
        courses.filter { it.plannedAt <= now }.sortedBy(Course::plannedAt).forEach { course ->
            ledger.handIn(
                course,
                course.plannedAt,
            ) { entry, finding -> Words.reason(finding.code, entry.purchase.category, dice("reason", entry.id)) }
        }
        val asked = courses.filter { it.standing.state != ClaimState.draft }.mapNotNull(::decide).sortedBy(Asked::at)
        asked.forEachIndexed { index, one -> answer(one, next = asked.getOrNull(index + 1)?.at) }
        val inFinance =
            courses
                .filter {
                    it.standing.state == ClaimState.finance_review && it.standing.managerStep != null
                }.sortedBy { it.standing.managerStep!!.at }
        inFinance.forEachIndexed {
            index,
            course,
            ->
            approveInFinance(
                course,
                next =
                    inFinance
                        .getOrNull(index + 1)
                        ?.standing
                        ?.managerStep
                        ?.at,
            )
        }
        val batches = payBack()
        return Books(
            people = Cast.members.map { it.book(since = Dubai.startOf(firstDay) + it.number.minutes) },
            cards = Cast.members.mapNotNull(Member::cardBook),
            budgets = Budgeting.until(firstDay, today),
            claims = courses.filter { it.createdAt <= now && it.entries.isNotEmpty() }.map(Course::book),
            expenses = ledger.expenses(::vatDecision),
            payments = ledger.payments(debts),
            batches = batches,
            repayments = debts.map(Debt::book),
        ).withActivity { dice(*it) }
    }

    private fun entries(): Map<Member, List<Entry>> {
        val shopping = Shopping(seed, ground.holidays, ground.rates, firstDay)
        return Cast.members.associateWith { member ->
            shopping.of(member, Dubai.dayOf(now)).filter { it.at <= now }.map { purchase ->
                val currency = purchase.bill.total.currency
                val rate = ground.rates.on(purchase.day, currency) ?: error("no rate for $currency on ${purchase.day}")
                val dice = dice("pin", purchase.key)
                val by = if (dice.chance(70)) member else finance(member, null, dice)
                Entry(
                    purchase,
                    rate,
                    dice("entry", purchase.key),
                    DemoStep(
                        by.id,
                        purchase.capturedAt + dice.between(2, 110).hours,
                    ),
                )
            }
        }
    }

    private fun dice(vararg about: Any): Dice = Dice.of(seed, *about)

    // ---------------------------------------------------------------- what goes into which claim

    private fun coursesOf(member: Member): List<Course> {
        val dice = dice("habits", member.number)
        val length = if (member.manager == null) 7 else dice.one(listOf(7, 14, 14, 14, 21, 28))
        // Some collect in a draft from the first receipt on, some put everything together on the day.
        val collects = dice.chance(60)
        val all = ledger.captured.getValue(member)
        val result = mutableListOf<Course>()
        val waiting = all.filter { it.purchase.trip == null }.toMutableList()
        for ((trip, spent) in all.filter { it.purchase.trip != null }.groupBy { it.purchase.trip!! }) {
            val wait = dice("trip claim", member.number, trip.start)
            val planned =
                desk.after(
                    Dubai.startOf(trip.end),
                    (24 * wait.between(1, 6) + wait.between(9, 17)).hours + wait.below(60).minutes,
                )
            val (inTime, late) = spent.partition { it.purchase.capturedAt < planned }
            waiting += late
            if (inTime.isNotEmpty()) {
                result +=
                    course(member, trip.title, inTime.first().purchase.capturedAt + 2.minutes, planned, inTime)
            }
        }
        waiting.sortBy { it.purchase.capturedAt }
        var start = firstDay.minus(dice.below(length), DateTimeUnit.DAY)
        while (start <= today) {
            val end = start.plus(length - 1, DateTimeUnit.DAY)
            val luck = dice("period", member.number, start)
            val planned =
                desk.after(
                    Dubai.startOf(end),
                    (24 * luck.between(1, 3) + luck.between(9, 17)).hours + luck.below(60).minutes,
                )
            val ready = waiting.filter { it.purchase.day <= end && it.purchase.capturedAt < planned }
            // A single taxi waits for the next claim, unless it has waited before.
            if (ready.size > 1 || ready.any { it.purchase.day < start } || (planned > now && ready.isNotEmpty())) {
                waiting -= ready.toSet()
                val days = LocalDateRange(ready.minOf { it.purchase.day }, ready.maxOf { it.purchase.day })
                val most =
                    ready
                        .groupBy { it.purchase.category }
                        .maxBy { (_, some) ->
                            some.sumOf { it.facts.amountAed.amount }
                        }.key
                val created =
                    if (collects) {
                        ready.first().purchase.capturedAt + 1.minutes
                    } else {
                        planned -
                            luck.between(15, 80).minutes
                    }
                result += course(member, Words.title(most, days), created, planned, ready)
            }
            start = end.plus(1, DateTimeUnit.DAY)
        }
        return result.filter { it.createdAt <= now }
    }

    private fun course(
        member: Member,
        title: String,
        createdAt: Instant,
        plannedAt: Instant,
        entries: List<Entry>,
    ): Course {
        val about = dice("claim", member.number, entries.first().purchase.key)
        val course = Course(member, title, createdAt, plannedAt, entries, ledger.flow, about)
        // Until somebody begins the claim, its receipts lie around.
        if (createdAt <= now) entries.forEach { it.course = course }
        return course
    }

    // ---------------------------------------------------------------- the way of a claim

    /** A claim that came back with a question, and what its owner is going to say. */
    private class Asked(
        val course: Course,
        val at: Instant,
        val answer: String,
    )

    /** The first look at a claim, mostly by the manager. @return the question, if there is one. */
    private fun decide(course: Course): Asked? {
        val dice = dice("fate", course.id)
        val decider = deciderOf(course)
        val warning = course.warnings.firstOrNull()
        val rejects = if (warning == null) 2 else 5
        val asks = if (warning == null) 7 else 26
        val at = desk.after(course.plannedAt, wait(dice))
        if (at > now) return null
        when (dice.below(100)) {
            in 0 until rejects -> {
                course.act(at, decider, ClaimAction.reject, dice.one(Words.rejections))
            }

            in rejects until rejects + asks -> {
                val category = (warning?.first ?: course.entries.first()).purchase.category
                val (question, answer) = Words.question(warning?.second?.code, category, dice)
                course.act(at, decider, ClaimAction.request_changes, question)
                return Asked(course, at, answer)
            }

            else -> {
                course.act(at, decider, ClaimAction.approve)
            }
        }
        return null
    }

    /** The owner answers and hands it in again, and the second time it is approved. */
    private fun answer(
        asked: Asked,
        next: Instant?,
    ) {
        val course = asked.course
        val dice = dice("answer", course.id)
        val at = desk.at(lastOne(asked.at, asked.at + wait(dice) + 3.hours, next, dice))
        if (at > now) return
        course.act(at, course.owner, ClaimAction.submit, asked.answer)
        val again = desk.after(at, wait(dice))
        if (again <= now) course.act(again, deciderOf(course), ClaimAction.approve)
    }

    /** What is above the threshold of the manager goes to somebody in finance. */
    private fun approveInFinance(
        course: Course,
        next: Instant?,
    ) {
        val dice = dice("finance", course.id)
        val since = course.standing.managerStep!!.at
        val at = desk.at(lastOne(since, since + wait(dice) + 20.hours, next, dice))
        val by = finance(course.owner, course.owner.manager?.let(Cast.byNumber::getValue), dice)
        if (at <= now) course.act(at, by, ClaimAction.approve)
    }

    /** People leave the last one on the table until the next one comes, but not for ever. So there is nearly always one to look at. */
    private fun lastOne(
        since: Instant,
        natural: Instant,
        next: Instant?,
        dice: Dice,
    ): Instant {
        val latest = since + 12.days
        // Thrown also when there is no next one yet: what the dice say after this must not depend on it.
        val pause = dice.between(1, 5).hours
        val afterNext = if (next == null) latest else minOf(latest, next + pause)
        return maxOf(natural, afterNext)
    }

    private fun deciderOf(course: Course): Member =
        course.owner.manager?.let(Cast.byNumber::getValue) ?: finance(course.owner, null, dice("decider", course.id))

    /** Most look at it on the same or the next day, some are on the way for a week. */
    private fun wait(dice: Dice) =
        when (dice.below(100)) {
            in 0..54 -> dice.between(1, 20).hours
            in 55..84 -> dice.between(24, 60).hours
            else -> dice.between(72, 170).hours
        } + dice.below(60).minutes

    private fun finance(
        owner: Member,
        before: Member?,
        dice: Dice,
    ): Member = dice.one(accountants.filter { it != owner && it != before })

    // ---------------------------------------------------------------- the money

    private fun debt(entry: Entry): Debt? {
        val dice = dice("private", entry.id)
        val at = entry.reportedAt + dice.between(5, 90).hours
        if (at > now) return null
        return Debt(entry, dice.id(at), ledger.billed(entry), at, dice.one(Words.privateNotes))
    }

    /** Twice a week finance pays: the new payment is made in the morning, the one before is at the bank by noon. So one is always on its way. */
    private fun payBack(): List<DemoBatch> {
        val days =
            generateSequence(firstDay) { it.plus(1, DateTimeUnit.DAY) }
                .takeWhile { it <= today.plus(10, DateTimeUnit.DAY) }
                .filter { it.dayOfWeek == DayOfWeek.MONDAY || it.dayOfWeek == DayOfWeek.THURSDAY }
                .map(desk::openDay)
                .distinct()
                .toList()
        val open = courses.filter { it.standing.state == ClaimState.approved }.sortedBy { it.approvedAt }.toMutableList()
        val made = mutableListOf<DemoBatch>()
        days.zipWithNext().forEachIndexed { index, (day, next) ->
            val dice = dice("payment", day)
            val at = Dubai.startOf(day) + 10.hours + dice.below(55).minutes
            if (at > now) return@forEachIndexed
            val by = accountants[1 + index % 2]
            val ready = open.filter { it.approvedAt!! < at && it.owner != by }
            if (ready.isEmpty()) return@forEachIndexed
            open -= ready.toSet()
            val id = dice.id(at)
            val paidAt = Dubai.startOf(next) + 12.hours + dice.below(50).minutes
            val lines =
                ready.groupBy(Course::owner).toList().sortedBy { (owner, _) -> owner.name.en }.map { (owner, claims) ->
                    var left = claims.map(Course::payable).sum()
                    val kept =
                        debts.filter { it.entry.owner == owner && it.keptIn == null && it.at < at }.filter { debt ->
                            (
                                debt.amount <=
                                    left
                            ).also { if (it) left -= debt.amount }
                        }
                    DemoLine(
                        owner.id,
                        owner.name.en,
                        owner.iban,
                        kept.map(Debt::amount).sum(),
                        claims.map { it.id to it.payable },
                    ) to
                        kept
                }
            ready.forEach { it.pay(at, by, PaymentStep.put_into_batch) }
            val isPaid = paidAt <= now
            val closer = accountants[2 - index % 2]
            if (isPaid) ready.forEach { it.pay(paidAt, closer, PaymentStep.batch_paid) }
            val batch =
                DemoBatch(
                    id,
                    by.id,
                    at,
                    next.takeIf { isPaid },
                    DemoStep(closer.id, paidAt).takeIf { isPaid },
                    lines.map { it.first },
                )
            lines.flatMap { it.second }.forEach { it.keptIn = batch }
            made += batch
        }
        return made
    }

    // ---------------------------------------------------------------- the VAT

    /** Finance looks at what only a person can answer, some days after the approval, and at the rest before the return of the quarter is due. */
    private fun vatDecision(entry: Entry): DemoVatDecision? {
        val approved = entry.course?.approvedAt ?: return null
        if (!Vat.judge(entry.facts, entry.rate).mayBeDecided) return null
        val dice = dice("vat", entry.id)
        val quarter = Quarter.of(entry.purchase.day)
        val soon = desk.after(approved, (24 * dice.between(2, 28)).hours)
        val last = desk.at(Dubai.startOf(quarter.endsOn) + (24 * dice.between(9, 24) + 11).hours)
        val at = if (dice.chance(62)) soon else maxOf(soon, last)
        if (at > now) return null
        val reclaims = dice.chance(if (entry.purchase.category == CategoryCode.phone) 65 else 86)
        return DemoVatDecision(
            if (reclaims) VatDecision.reclaim else VatDecision.refuse,
            dice.one(if (reclaims) Words.reclaims else Words.refusals),
            finance(entry.owner, null, dice).id,
            at,
        )
    }

    private companion object {
        /** The finance director first; she signs, the other two do the daily work. */
        val accountants = listOf(104, 105, 138).map(Cast.byNumber::getValue)
    }
}
