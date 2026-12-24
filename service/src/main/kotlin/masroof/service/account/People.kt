package masroof.service.account

import masroof.core.LocalText
import masroof.service.api.Person
import masroof.service.db.PersonTable
import org.jetbrains.exposed.v1.core.ResultRow
import kotlin.uuid.Uuid

/** A person as somebody in [world] sees them. The whole IBAN leaves the server only in the file for the bank. */
fun ResultRow.toPerson(world: Uuid): Person =
    Person(
        id = this[PersonTable.id],
        name = LocalText(this[PersonTable.name], this[PersonTable.nameAr]),
        email = this[PersonTable.email],
        jobTitle = LocalText(this[PersonTable.jobTitle], this[PersonTable.jobTitleAr]),
        role = this[PersonTable.role],
        grade = this[PersonTable.grade],
        departmentId = this[PersonTable.departmentId],
        managerId = this[PersonTable.managerId],
        ibanEnd = this[PersonTable.iban]?.takeLast(IBAN_END),
        active = this[PersonTable.active],
        editable = this[PersonTable.worldId] == world,
        version = this[PersonTable.version],
    )

private const val IBAN_END = 4
