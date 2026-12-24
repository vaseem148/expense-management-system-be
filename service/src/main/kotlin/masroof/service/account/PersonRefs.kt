package masroof.service.account

import masroof.core.LocalText
import masroof.service.api.PersonRef
import masroof.service.db.PersonTable
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.uuid.Uuid

/** Names for people that are only mentioned: who approved, who wrote a comment, who made a payment. */
fun JdbcTransaction.personRefs(ids: Collection<Uuid>): Map<Uuid, PersonRef> =
    if (ids.isEmpty()) {
        emptyMap()
    } else {
        PersonTable
            .select(PersonTable.id, PersonTable.name, PersonTable.nameAr, PersonTable.departmentId)
            .where { PersonTable.id inList ids.distinct() }
            .associate {
                it[PersonTable.id] to
                    PersonRef(
                        it[PersonTable.id],
                        LocalText(it[PersonTable.name], it[PersonTable.nameAr]),
                        it[PersonTable.departmentId],
                    )
            }
    }
