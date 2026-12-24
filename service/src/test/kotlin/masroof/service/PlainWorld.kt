package masroof.service

import masroof.core.LocalText
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.service.db.DepartmentTable
import masroof.service.db.PersonTable
import masroof.service.session.WorldMaker
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** The least that a visitor needs: one person for each role, and the manager is the manager of the others. They have nothing yet, so a test knows what is there. */
class PlainWorld : WorldMaker {
    private class Somebody(
        val role: Role,
        val grade: Grade,
        val department: String,
        val name: LocalText,
        val job: LocalText,
        val iban: String,
    )

    private val people =
        listOf(
            Somebody(
                Role.manager,
                Grade.principal,
                "STR",
                LocalText("Noura Al Falasi", "نورة الفلاسي"),
                LocalText("Head of Strategy", "رئيسة قسم الاستراتيجية"),
                "AE540330000010000000201",
            ),
            Somebody(
                Role.employee,
                Grade.consultant,
                "STR",
                LocalText("Karim Osman", "كريم عثمان"),
                LocalText("Consultant", "مستشار"),
                "AE270330000010000000202",
            ),
            Somebody(
                Role.finance,
                Grade.consultant,
                "FIN",
                LocalText("Meera Pillai", "ميرا بيلاي"),
                LocalText("Accountant", "محاسبة"),
                "AE970330000010000000203",
            ),
            Somebody(
                Role.admin,
                Grade.principal,
                "PPL",
                LocalText("Tomas Novak", "توماس نوفاك"),
                LocalText("Office Manager", "مدير المكتب"),
                "AE700330000010000000204",
            ),
        )

    override fun fill(
        worldId: Uuid,
        role: Role,
        now: Instant,
    ): Uuid {
        val ids = people.associate { it.role to Uuid.generateV7() }
        for (somebody in people) {
            PersonTable.insert {
                it[id] = ids.getValue(somebody.role)
                it[PersonTable.worldId] = worldId
                it[email] = "${somebody.name.en.lowercase().replace(' ', '.')}@seventhdune.example"
                it[name] = somebody.name.en
                it[nameAr] = somebody.name.ar
                it[jobTitle] = somebody.job.en
                it[jobTitleAr] = somebody.job.ar
                it[PersonTable.role] = somebody.role
                it[grade] = somebody.grade
                it[departmentId] = departmentOf(somebody.department)
                it[managerId] = if (somebody.role == Role.manager) null else ids.getValue(Role.manager)
                it[iban] = somebody.iban
                it[createdAt] = now
            }
        }
        return ids.getValue(role)
    }

    private fun departmentOf(code: String): Uuid =
        DepartmentTable.select(DepartmentTable.id).where { DepartmentTable.code eq code }.single()[DepartmentTable.id]
}
