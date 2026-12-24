package masroof.service.system

import masroof.core.LocalText
import masroof.service.api.CompanyInfo
import masroof.service.api.fils
import masroof.service.db.CompanyTable
import masroof.service.db.Store
import org.jetbrains.exposed.v1.jdbc.selectAll

/** The company whose expenses these are. It is written by the migration and does not change while the server runs. */
class Company(
    private val store: Store,
) {
    @Volatile
    private var known: CompanyInfo? = null

    suspend fun info(): CompanyInfo =
        known ?: store
            .read {
                CompanyTable.selectAll().single().let {
                    CompanyInfo(
                        name = LocalText(it[CompanyTable.name], it[CompanyTable.nameAr]),
                        trn = it[CompanyTable.trn],
                        financeAbove = it[CompanyTable.financeAboveFils].fils(),
                    )
                }
            }.also { known = it }
}
