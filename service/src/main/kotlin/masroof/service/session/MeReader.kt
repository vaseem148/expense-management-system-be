package masroof.service.session

import masroof.core.expense.Role
import masroof.service.account.toPerson
import masroof.service.api.DemoInfo
import masroof.service.api.Me
import masroof.service.api.Permission
import masroof.service.api.ProblemCode
import masroof.service.db.PersonTable
import masroof.service.db.Store
import masroof.service.db.WorldTable
import masroof.service.http.refuse
import masroof.service.system.Company
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

/** Who somebody is, and what the app may offer them. The server decides again with every request; this only avoids dead buttons. */
class MeReader(
    private val store: Store,
    private val company: Company,
) {
    suspend fun me(personId: Uuid): Me {
        val (row, leads) =
            store.read {
                val somebody =
                    PersonTable
                        .join(WorldTable, JoinType.INNER, PersonTable.worldId, WorldTable.id)
                        .selectAll()
                        .where { PersonTable.id eq personId }
                        .singleOrNull() ?: refuse(ProblemCode.signed_out)
                somebody to leadsSomebody(personId)
            }
        return Me(
            person = row.toPerson(row[PersonTable.worldId]),
            can = permissionsOf(row[PersonTable.role], leads),
            company = company.info(),
            demo = row[WorldTable.endsAt]?.let(::DemoInfo),
        )
    }

    companion object {
        private val finance =
            listOf(
                Permission.see_company,
                Permission.pay,
                Permission.decide_vat,
                Permission.set_budgets,
                Permission.see_people,
                Permission.see_activity,
            )

        /**
         * Approving is a matter of the people somebody leads, whatever the role, and of finance. An administrator writes the rules and
         * therefore never takes the step of finance.
         */
        fun permissionsOf(
            role: Role,
            leads: Boolean,
        ): List<Permission> =
            listOfNotNull(Permission.approve.takeIf { leads || role == Role.finance }) +
                when (role) {
                    Role.employee -> emptyList()
                    Role.manager -> listOf(Permission.see_team)
                    Role.finance -> finance
                    Role.admin -> finance + listOf(Permission.change_people, Permission.change_rules)
                }
    }
}

/** Inside a transaction: is there anybody whose manager is this person? */
fun leadsSomebody(personId: Uuid): Boolean =
    !PersonTable
        .select(PersonTable.id)
        .where { PersonTable.managerId eq personId }
        .empty()
