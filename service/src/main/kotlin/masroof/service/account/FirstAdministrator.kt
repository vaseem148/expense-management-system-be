package masroof.service.account

import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.service.FirstAdmin
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.DepartmentTable
import masroof.service.db.PersonTable
import masroof.service.db.Store
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * Somebody has to be the first. The administrator of the settings is made at the moment when they sign in, and only while there is nobody else
 * who could: later a change of the settings opens no door any more.
 */
class FirstAdministrator(
    private val store: Store,
    private val clock: Clock,
    private val passwords: Passwords,
    private val wanted: FirstAdmin?,
) {
    suspend fun makeFor(email: String) {
        if (wanted == null || email != wanted.email.trim().lowercase()) return
        if (store.read { thereIsOne() }) return
        val hash = passwords.hash(wanted.password)
        store.write {
            PersonTable.insertIgnore {
                it[id] = Uuid.generateV7()
                it[worldId] = COMPANY_WORLD
                it[PersonTable.email] = email
                it[name] = "Administrator"
                it[nameAr] = "المسؤول"
                it[jobTitle] = "Administrator"
                it[jobTitleAr] = "مسؤول النظام"
                it[role] = Role.admin
                it[grade] = Grade.principal
                it[departmentId] =
                    DepartmentTable.select(DepartmentTable.id).orderBy(DepartmentTable.position).first()[DepartmentTable.id]
                it[passwordHash] = hash
                it[createdAt] = clock.now()
            }
        }
    }

    /** The administrator of the demo company has no password: nobody can sign in as that one. */
    private fun thereIsOne(): Boolean =
        !PersonTable
            .select(PersonTable.id)
            .where {
                (PersonTable.worldId eq COMPANY_WORLD) and (PersonTable.role eq Role.admin) and (PersonTable.active eq true) and
                    PersonTable.passwordHash.isNotNull()
            }.empty()
}
