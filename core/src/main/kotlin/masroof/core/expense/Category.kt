package masroof.core.expense

import masroof.core.LocalText
import masroof.core.expense.CategoryUnit.night
import masroof.core.expense.CategoryUnit.none
import masroof.core.expense.CategoryUnit.person
import masroof.core.vat.VatStatus
import masroof.core.vat.VatStatus.blocked
import masroof.core.vat.VatStatus.no_vat
import masroof.core.vat.VatStatus.recoverable
import masroof.core.vat.VatStatus.review
import kotlin.uuid.Uuid

/** What `units` of an expense counts: nothing (1), people at the table, or nights. */
enum class CategoryUnit { none, person, night }

/**
 * The fifteen kinds of expense. What a kind means for the rules and for the VAT stands here and nowhere else; the database only knows id and code.
 *
 * `vat` is what usually comes out for this kind when the receipt is in order; `masroof.core.vat` gives the reasons.
 */
enum class CategoryCode(
    val unit: CategoryUnit,
    val vat: VatStatus,
    val label: LocalText,
) {
    client_meal(person, blocked, LocalText("Meal with clients", "وجبة مع عملاء")),
    travel_meal(person, recoverable, LocalText("Meal on a business trip", "وجبة في رحلة عمل")),
    hotel(night, recoverable, LocalText("Hotel", "فندق")),
    flight(none, no_vat, LocalText("Flight", "رحلة جوية")),
    taxi(none, no_vat, LocalText("Taxi and public transport", "سيارة أجرة ومواصلات")),
    fuel_parking(none, review, LocalText("Fuel, tolls and parking", "وقود ورسوم طرق ومواقف")),
    software(none, recoverable, LocalText("Software and subscriptions", "برامج واشتراكات")),
    office(none, recoverable, LocalText("Office supplies", "لوازم مكتبية")),
    equipment(none, recoverable, LocalText("Equipment", "أجهزة ومعدات")),
    phone(none, review, LocalText("Phone and internet", "هاتف وإنترنت")),
    training(none, recoverable, LocalText("Courses and conferences", "دورات ومؤتمرات")),
    team_event(person, blocked, LocalText("Team event and gifts", "فعالية للفريق وهدايا")),
    government_fee(none, no_vat, LocalText("Government and visa fees", "رسوم حكومية وتأشيرات")),
    fine(none, no_vat, LocalText("Traffic fine", "مخالفة مرورية")),
    other(none, review, LocalText("Something else", "شيء آخر")),
}

/** A category as it stands in the database: its id with its code. */
data class Category(
    val id: Uuid,
    val code: CategoryCode,
)
