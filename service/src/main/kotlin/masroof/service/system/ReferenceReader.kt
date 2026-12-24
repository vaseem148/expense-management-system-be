package masroof.service.system

import masroof.core.LocalText
import masroof.core.calendar.Dubai
import masroof.core.calendar.UaeHolidays
import masroof.core.expense.CategoryCode
import masroof.core.money.Currency
import masroof.core.money.Rate
import masroof.core.money.Rates
import masroof.core.rule.RuleCode
import masroof.core.vat.VatStatus
import masroof.service.api.CategoryInfo
import masroof.service.api.CurrencyInfo
import masroof.service.api.DepartmentInfo
import masroof.service.api.HolidayInfo
import masroof.service.api.Reference
import masroof.service.db.CategoryTable
import masroof.service.db.DepartmentTable
import masroof.service.db.RuleTable
import masroof.service.db.Store
import masroof.service.session.Caller
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** The lists that forms and filters need. The app keeps them on the device. */
class ReferenceReader(
    private val store: Store,
    private val clock: Clock,
    private val rates: Rates,
) {
    suspend fun reference(caller: Caller): Reference {
        val today = Dubai.today(clock)
        return store.read {
            val blocked = blockedCategories(caller)
            Reference(
                categories =
                    CategoryTable.selectAll().orderBy(CategoryTable.position).map {
                        val code = it[CategoryTable.code]
                        CategoryInfo(
                            id = it[CategoryTable.id],
                            code = code,
                            name = LocalText(it[CategoryTable.name], it[CategoryTable.nameAr]),
                            icon = code,
                            unit = it[CategoryTable.unit],
                            vatStatus = CategoryCode.entries.firstOrNull { known -> known.name == code }?.vat ?: VatStatus.review,
                            allowed = it[CategoryTable.id] !in blocked,
                        )
                    },
                departments =
                    DepartmentTable.selectAll().orderBy(DepartmentTable.position).map {
                        DepartmentInfo(
                            id = it[DepartmentTable.id],
                            code = it[DepartmentTable.code],
                            name = LocalText(it[DepartmentTable.name], it[DepartmentTable.nameAr]),
                        )
                    },
                currencies =
                    Currency.entries.mapNotNull { currency ->
                        val rate = if (currency == Currency.AED) Rate.dirham(today) else rates.on(today, currency)
                        rate?.let { CurrencyInfo(currency, currency.label, currency.decimals, it.micro) }
                    },
                samples = samples,
                holidays =
                    UaeHolidays.list
                        .filter { it.day.year in today.year - 1..today.year + 1 }
                        .map { HolidayInfo(it.day, it.name) },
            )
        }
    }

    /** The visitor's own copy of the rule counts, if there is one. */
    private fun blockedCategories(caller: Caller): Set<Uuid> =
        RuleTable
            .selectAll()
            .where { (RuleTable.code eq RuleCode.category_blocked) and (RuleTable.worldId inList caller.worlds) }
            .maxByOrNull { it[RuleTable.worldId] == caller.worldId }
            ?.takeIf { it[RuleTable.active] }
            ?.get(RuleTable.settings)
            ?.categoryIds
            .orEmpty()
            .toSet()
}
