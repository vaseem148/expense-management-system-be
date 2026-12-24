package masroof.service.payment

import masroof.core.LocalText
import masroof.service.api.PaymentState
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.api.fils
import masroof.service.csv.Cell
import masroof.service.csv.Csv
import masroof.service.db.PaymentBatchTable
import masroof.service.expense.Sight
import masroof.service.http.refuse
import kotlin.uuid.Uuid

/** The file with which the bank pays a batch. */
internal class BankFile(
    val name: String,
    val bytes: ByteArray,
) {
    companion object {
        fun of(
            me: Sight,
            batchId: Uuid,
        ): BankFile {
            val batch = PaymentRows.row(me, batchId) ?: refuse(ProblemCode.not_found)
            val state = batch[PaymentBatchTable.state]
            // Whoever uploads the file of a cancelled batch pays people twice: their claims go into the next one.
            if (state == PaymentState.cancelled) refuse(ProblemCode.wrong_state, ProblemDetails(state = state.name))
            val number = batch[PaymentBatchTable.number]
            val claims = PaymentRows.claims(batchId)
            val csv = Csv("Beneficiary Name", "Beneficiary IBAN", "Amount", "Currency", "Reference", "Purpose")
            for (line in PaymentRows.lines(batchId)) {
                if (line.net == 0L) continue
                csv.row(
                    Cell.text(line.payee),
                    Cell.text(line.iban),
                    Cell.amount(line.net.fils()),
                    Cell.text("AED"),
                    Cell.text(number),
                    Cell.text("Expenses " + claims[line.person.id].orEmpty().joinToString(" ") { it.number.orEmpty() }),
                )
            }
            return BankFile("masroof-$number.csv", csv.toString().encodeToByteArray())
        }
    }
}
