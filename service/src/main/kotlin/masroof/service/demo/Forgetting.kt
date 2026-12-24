package masroof.service.demo

import masroof.service.db.ActivityTable
import masroof.service.db.BudgetTable
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.CardTable
import masroof.service.db.CardTransactionTable
import masroof.service.db.ClaimTable
import masroof.service.db.DemoStateTable
import masroof.service.db.ExpenseTable
import masroof.service.db.PaymentBatchTable
import masroof.service.db.PersonTable
import masroof.service.db.ReceiptTable
import masroof.service.db.RepaymentTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.uuid.Uuid

/** Takes the company of an older story out, in the order that the foreign keys allow. Real accounts and what they did stay. */
@Suppress("UnusedReceiverParameter")
internal fun JdbcTransaction.forgetDemoCompany(people: List<Uuid>) {
    DemoStateTable.deleteAll()
    ActivityTable.deleteWhere { (worldId eq COMPANY_WORLD) and ((ownerId inList people) or (byId inList people)) }
    RepaymentTable.deleteWhere { personId inList people }
    PaymentBatchTable.deleteWhere { createdBy inList people }
    CardTransactionTable.deleteWhere { holderId inList people }
    CardTable.deleteWhere { holderId inList people }
    ReceiptTable.deleteWhere { ownerId inList people }
    ExpenseTable.deleteWhere { ownerId inList people }
    ClaimTable.deleteWhere { ownerId inList people }
    BudgetTable.deleteWhere { worldId eq COMPANY_WORLD }
    PersonTable.update({ PersonTable.id inList people }) { it[managerId] = null }
    PersonTable.deleteWhere { id inList people }
}
