package masroof.service.vat

import io.ktor.http.ContentType
import io.ktor.http.withCharset
import masroof.core.calendar.Quarter
import masroof.service.Part
import masroof.service.api.VatDecisionRequest
import masroof.service.db.Store
import masroof.service.http.Answer
import masroof.service.http.Request
import masroof.service.http.ok
import org.koin.dsl.module

/** The VAT that comes back: quarters, their lines, decisions, the file for the tax adviser. */
val vatPart =
    Part(
        module =
            module {
                single { VatReports(get()) }
                single { VatDecisions(get()) }
            },
        operations = { koin ->
            val store = koin.get<Store>()
            val reports = koin.get<VatReports>()
            val decisions = koin.get<VatDecisions>()

            on("listQuarters") { ok(store.read { reports.quarters(caller) }) }
            on("getQuarter") {
                val filter = VatFilter(choice("status"), uuid("categoryId"), text("q"))
                ok(store.read { reports.report(this, caller, quarter, filter, page, limit) })
            }
            on("getQuarterCsv") {
                val csv = store.read { reports.csv(this, caller, quarter) }
                Answer.File(
                    csv.toString().encodeToByteArray(),
                    ContentType.Text.CSV.withCharset(Charsets.UTF_8),
                    "masroof-vat-$quarter.csv",
                )
            }
            on("decideVat") {
                val wanted = body<VatDecisionRequest>()
                ok(store.write { decisions.decide(this, caller, pathId, wanted) })
            }
        },
    )

/** The contract has checked how it is written. */
private val Request.quarter: Quarter get() = checkNotNull(Quarter.parse(path("quarter")))
