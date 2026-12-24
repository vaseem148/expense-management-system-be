package masroof.service.payment

import io.ktor.http.ContentType
import io.ktor.http.withCharset
import masroof.service.Part
import masroof.service.api.NewPayment
import masroof.service.api.PaymentActionRequest
import masroof.service.db.Store
import masroof.service.expense.sight
import masroof.service.http.Answer
import masroof.service.http.created
import masroof.service.http.ok
import org.koin.dsl.module

/** Approved claims become money on somebody's account. */
val paymentPart =
    Part(
        module = module { single { Payments(get()) } },
        operations = { koin ->
            val store = koin.get<Store>()
            val payments = koin.get<Payments>()

            on("listPayable") { store.read { ok(Dues.list(this, caller.sight)) } }
            on("listPayments") { store.read { ok(PaymentRows.page(this, caller.sight, choice("state"), page, limit)) } }
            on("createPayment") {
                val wanted = body<NewPayment>()
                once { created(payments.create(this, caller.sight, wanted)) }
            }
            on("getPayment") { store.read { ok(payments.show(this, caller.sight, pathId)) } }
            on("actOnPayment") {
                val wanted = body<PaymentActionRequest>()
                once { ok(payments.act(this, caller.sight, pathId, wanted)) }
            }
            on("getPaymentCsv") {
                val file = store.read { BankFile.of(caller.sight, pathId) }
                Answer.File(file.bytes, ContentType.Text.CSV.withCharset(Charsets.UTF_8), file.name)
            }
        },
    )
