package masroof.service.admin

import masroof.core.calendar.Dubai
import masroof.core.expense.Role
import masroof.service.account.toPerson
import masroof.service.api.ActivityKind
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.Link
import masroof.service.api.LinkKind
import masroof.service.api.NewPerson
import masroof.service.api.Page
import masroof.service.api.Person
import masroof.service.api.PersonFields
import masroof.service.api.PersonUpdate
import masroof.service.api.ProblemCode
import masroof.service.api.ProblemDetails
import masroof.service.db.DepartmentTable
import masroof.service.db.PersonTable
import masroof.service.db.containsWords
import masroof.service.db.lockPeople
import masroof.service.expense.Findings
import masroof.service.http.checkVersion
import masroof.service.http.invalid
import masroof.service.http.refuse
import masroof.service.session.Caller
import masroof.service.session.Sessions
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.JdbcTransaction
import org.jetbrains.exposed.v1.jdbc.insertIgnore
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Clock
import kotlin.uuid.Uuid

/** The filters of the list. What is null does not filter. */
data class PeopleFilter(
    val role: Role? = null,
    val departmentId: Uuid? = null,
    val active: Boolean? = null,
    val words: String? = null,
)

/**
 * The people of the company: who they are, what they may do and who decides about their claims. Changes happen one after the other for a whole world,
 * because the questions that they raise are about all people together: is there still an administrator, do managers go round in a circle, who
 * takes over the people of somebody who leaves.
 */
class PeopleEditor(
    private val clock: Clock,
    private val sessions: Sessions,
) {
    fun list(
        viewer: Caller,
        filter: PeopleFilter,
        page: Int,
        limit: Int,
    ): Page<Person> {
        val matching = PersonTable.selectAll().where { (PersonTable.worldId inList viewer.worlds) and conditions(filter) }
        val total = matching.copy().count().toInt()
        val items =
            matching
                .orderBy(PersonTable.name to SortOrder.ASC, PersonTable.id to SortOrder.ASC)
                .limit(limit)
                .offset((page - 1L) * limit)
                .map { it.toPerson(viewer.worldId) }
        return Page(items, page, limit, total)
    }

    /** [passwordHash] belongs to a real account. In the demo it is null and the new person cannot sign in. */
    fun create(
        tx: JdbcTransaction,
        caller: Caller,
        wanted: NewPerson,
        passwordHash: String?,
    ): Person {
        val everybody = everybody(tx, caller)
        if (everybody.size >= MOST_PEOPLE) invalid("email", FieldProblemCode.too_many, MOST_PEOPLE.toLong())
        val email = wanted.email.lowercase()
        checkEmail(caller, email, except = null)
        val problems = problems(wanted, wanted.iban, everybody)
        if (problems.isNotEmpty()) invalid(problems)
        val now = clock.now()
        val id = Uuid.generateV7()
        val inserted =
            PersonTable.insertIgnore {
                it[PersonTable.id] = id
                it[worldId] = caller.worldId
                it[PersonTable.email] = email
                it.write(wanted)
                it[managerId] = wanted.managerId
                it[iban] = wanted.iban
                it[PersonTable.passwordHash] = passwordHash
                it[createdAt] = now
            }
        if (inserted.insertedCount == 0) refuse(ProblemCode.email_taken)
        tell(tx, caller, ActivityKind.person_created, id, wanted.name.en)
        return show(caller, id)
    }

    fun update(
        tx: JdbcTransaction,
        caller: Caller,
        id: Uuid,
        wanted: PersonUpdate,
    ): Person {
        val seen =
            PersonTable
                .selectAll()
                .where { (PersonTable.id eq id) and (PersonTable.worldId inList caller.worlds) }
                .singleOrNull() ?: refuse(ProblemCode.not_found)
        caller.mustOwn(seen[PersonTable.worldId])
        val everybody = everybody(tx, caller)
        val before = everybody.getValue(id)
        checkVersion(wanted.version, before.version)
        val email = wanted.email.lowercase()
        checkEmail(caller, email, except = id)
        val newIban = if (wanted.iban == PersonUpdate.UNCHANGED) null else wanted.iban
        val problems = problems(wanted, newIban, everybody, id)
        if (problems.isNotEmpty()) invalid(problems)
        val losesAdmin = before.isAdmin && !(wanted.active && wanted.role == Role.admin)
        if (losesAdmin && everybody.values.none { it.isAdmin && it.id != id }) refuse(ProblemCode.last_admin)
        val managers = managersAfter(id, wanted, everybody)

        PersonTable.update({ PersonTable.id eq id }) {
            it[PersonTable.email] = email
            it.write(wanted)
            it[active] = wanted.active
            if (wanted.iban != PersonUpdate.UNCHANGED) it[iban] = wanted.iban
        }
        val moved = managers.filter { (person, manager) -> everybody.getValue(person).managerId != manager }
        for ((person, manager) in moved) PersonTable.update({ PersonTable.id eq person }) { it[managerId] = manager }
        for (person in moved.keys + id) PersonTable.update({ PersonTable.id eq person }) { it[version] = version + 1 }
        if (!wanted.active) sessions.endAll(id)
        // Limits depend on the grade.
        if (wanted.grade != seen[PersonTable.grade]) Findings(tx, id).recheck(Dubai.today(clock))
        tell(tx, caller, ActivityKind.person_changed, id, wanted.name.en)
        return show(caller, id)
    }

    private class Somebody(
        val id: Uuid,
        val role: Role,
        val active: Boolean,
        val managerId: Uuid?,
        val version: Int,
    ) {
        val isAdmin: Boolean get() = active && role == Role.admin
        val mayManage: Boolean get() = active && role != Role.employee
    }

    /** Everybody of the caller's world, locked and then read. */
    private fun everybody(
        tx: JdbcTransaction,
        caller: Caller,
    ): Map<Uuid, Somebody> {
        val own = PersonTable.worldId eq caller.worldId
        tx.lockPeople(PersonTable.select(PersonTable.id).where { own }.map { it[PersonTable.id] })
        return PersonTable
            .select(PersonTable.id, PersonTable.role, PersonTable.active, PersonTable.managerId, PersonTable.version)
            .where { own }
            .associate {
                it[PersonTable.id] to
                    Somebody(
                        it[PersonTable.id],
                        it[PersonTable.role],
                        it[PersonTable.active],
                        it[PersonTable.managerId],
                        it[PersonTable.version],
                    )
            }
    }

    /**
     * Who is whose manager afterwards, or why that cannot be. Whoever is switched off or becomes an employee has nobody reporting to them any more: `reportsTo`
     * takes these people over. If that is one of them, the manager of the person who leaves becomes theirs.
     */
    private fun managersAfter(
        id: Uuid,
        wanted: PersonUpdate,
        everybody: Map<Uuid, Somebody>,
    ): Map<Uuid, Uuid?> {
        val managers = everybody.mapValues { it.value.managerId }.toMutableMap()
        managers[id] = wanted.managerId
        val reports = everybody.values.filter { it.managerId == id }.map(Somebody::id)
        val staysManager = wanted.active && wanted.role != Role.employee
        if (reports.isNotEmpty() && !staysManager) {
            val next = wanted.reportsTo ?: refuse(ProblemCode.manager_needed, ProblemDetails(count = reports.size))
            managerProblem("reportsTo", next, everybody, id)?.let { invalid(listOf(it)) }
            reports.forEach { managers[it] = if (it == next) wanted.managerId else next }
        }
        for (start in listOf(id) + reports) {
            if (goesRound(start, managers)) {
                invalid(if (staysManager || reports.isEmpty()) "managerId" else "reportsTo", FieldProblemCode.not_allowed)
            }
        }
        return managers
    }

    private fun goesRound(
        start: Uuid,
        managers: Map<Uuid, Uuid?>,
    ): Boolean {
        val seen = mutableSetOf(start)
        var next = managers[start]
        while (next != null) {
            if (!seen.add(next)) return true
            next = managers[next]
        }
        return false
    }

    private fun problems(
        wanted: PersonFields,
        iban: String?,
        everybody: Map<Uuid, Somebody>,
        self: Uuid? = null,
    ): List<FieldProblem> =
        blank(wanted) +
            listOfNotNull(
                FieldProblem("departmentId", FieldProblemCode.does_not_exist).takeIf {
                    DepartmentTable.select(DepartmentTable.id).where { DepartmentTable.id eq wanted.departmentId }.empty()
                },
                wanted.managerId?.let { managerProblem("managerId", it, everybody, self) },
                FieldProblem("iban", FieldProblemCode.format).takeIf { iban != null && !hasRightCheckDigits(iban) },
            )

    private fun blank(wanted: PersonFields): List<FieldProblem> =
        mapOf(
            "name.en" to wanted.name.en,
            "name.ar" to wanted.name.ar,
            "jobTitle.en" to wanted.jobTitle.en,
            "jobTitle.ar" to wanted.jobTitle.ar,
        ).filterValues(String::isBlank).keys.map { FieldProblem(it, FieldProblemCode.required) }

    /** A manager works here and is one. */
    private fun managerProblem(
        field: String,
        id: Uuid,
        everybody: Map<Uuid, Somebody>,
        self: Uuid?,
    ): FieldProblem? {
        val manager = everybody[id] ?: return FieldProblem(field, FieldProblemCode.does_not_exist)
        return FieldProblem(field, FieldProblemCode.not_allowed).takeIf { id == self || !manager.mayManage }
    }

    /** An address belongs to one person among all that this administrator sees. */
    private fun checkEmail(
        caller: Caller,
        email: String,
        except: Uuid?,
    ) {
        val taken =
            PersonTable
                .select(PersonTable.id)
                .where { (PersonTable.worldId inList caller.worlds) and (PersonTable.email eq email) }
                .any { it[PersonTable.id] != except }
        if (taken) refuse(ProblemCode.email_taken)
    }

    private fun UpdateBuilder<*>.write(fields: PersonFields) {
        this[PersonTable.name] = fields.name.en.trim()
        this[PersonTable.nameAr] = fields.name.ar.trim()
        this[PersonTable.jobTitle] = fields.jobTitle.en.trim()
        this[PersonTable.jobTitleAr] = fields.jobTitle.ar.trim()
        this[PersonTable.role] = fields.role
        this[PersonTable.grade] = fields.grade
        this[PersonTable.departmentId] = fields.departmentId
    }

    private fun tell(
        tx: JdbcTransaction,
        caller: Caller,
        kind: ActivityKind,
        id: Uuid,
        name: String,
    ) = ActivityLog.add(tx, caller.worldId, kind, clock.now(), caller.id, name, Link(LinkKind.person, id.toString()))

    private fun show(
        caller: Caller,
        id: Uuid,
    ): Person = person(id).toPerson(caller.worldId)

    private fun person(id: Uuid): ResultRow = PersonTable.selectAll().where { PersonTable.id eq id }.single()

    private fun conditions(filter: PeopleFilter): Op<Boolean> =
        listOfNotNull(
            filter.role?.let { PersonTable.role eq it },
            filter.departmentId?.let { PersonTable.departmentId eq it },
            filter.active?.let { PersonTable.active eq it },
            filter.words?.let {
                containsWords(
                    it,
                    PersonTable.name,
                    PersonTable.nameAr,
                    PersonTable.email,
                    PersonTable.jobTitle,
                    PersonTable.jobTitleAr,
                )
            },
        ).fold(Op.TRUE as Op<Boolean>) { one, other -> one and other }

    private companion object {
        /** In one world. Every change looks at all of them, so there must be an end. */
        const val MOST_PEOPLE = 2_000
    }
}
