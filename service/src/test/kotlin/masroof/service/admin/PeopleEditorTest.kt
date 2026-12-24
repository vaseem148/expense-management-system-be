package masroof.service.admin

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import masroof.core.LocalText
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.service.Department
import masroof.service.Reply
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.api.Client
import masroof.service.api.CreatedPerson
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.NewPerson
import masroof.service.api.Page
import masroof.service.api.Person
import masroof.service.api.PersonUpdate
import masroof.service.api.ProblemCode
import masroof.service.api.SignIn
import masroof.service.colleagueOfAll
import masroof.service.db.IdempotentRequestTable
import masroof.service.db.PersonTable
import masroof.service.emptyWorlds
import masroof.service.service
import masroof.service.signedIn
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import kotlin.uuid.Uuid

private const val RIGHT_IBAN = "AE070331234567890123456"

private fun somebody(
    email: String = "sara.haddad@seventhdune.example",
    managerId: Uuid? = null,
    role: Role = Role.employee,
    name: String = "Sara Haddad",
    departmentId: Uuid = Department.strategy.id,
    iban: String? = RIGHT_IBAN,
) = NewPerson(
    LocalText(name, "سارة حداد"),
    email,
    LocalText("Analyst", "محللة"),
    role,
    Grade.associate,
    departmentId,
    managerId,
    iban,
)

private fun Person.asUpdate(): PersonUpdate =
    PersonUpdate(name, email, jobTitle, role, grade, departmentId, managerId, active = active, version = version)

private suspend fun Visitor.add(person: NewPerson): Person = post("/people", person).body<CreatedPerson>().person

private suspend fun Visitor.save(
    person: Person,
    change: (PersonUpdate) -> PersonUpdate,
): Reply = put("/people/${person.id}", change(person.asUpdate()))

private suspend fun Visitor.people(query: String = "limit=100"): Page<Person> = get("/people?$query").body()

private suspend fun Visitor.personOf(id: Uuid): Person = people().items.single { it.id == id }

private suspend fun ServiceScope.managerOf(id: Uuid): Uuid? =
    store.read { PersonTable.select(PersonTable.managerId).where { PersonTable.id eq id }.single()[PersonTable.managerId] }

class PeopleEditorTest :
    StringSpec({
        "each filter keeps what it says" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val meera = tomas.colleague(Role.finance)
                    val shared = colleagueOfAll(Role.manager, Department.technology)
                    val sara = tomas.add(somebody())
                    val gone = tomas.add(somebody("left@seventhdune.example", name = "Left Behind"))
                    tomas.save(gone) { it.copy(active = false) }.status shouldBe 200

                    meera.people().total shouldBe 7
                    meera.people().items.map { it.name.en } shouldBe
                        meera
                            .people()
                            .items
                            .map { it.name.en }
                            .sorted()
                    meera
                        .people("role=manager")
                        .items
                        .map { it.id }
                        .contains(shared) shouldBe true
                    meera.people("role=manager").total shouldBe 2
                    meera.people("departmentId=${Department.technology.id}").items.map { it.id } shouldContainExactly
                        listOf(shared)
                    meera.people("active=false").items.map { it.id } shouldContainExactly listOf(gone.id)
                    meera.people("q=haddad%20analyst").items.map { it.id } shouldContainExactly listOf(sara.id)
                    meera.people("q=سارة&active=true").items.map { it.id } shouldContainExactly listOf(sara.id)
                    meera.personOf(shared).editable shouldBe false
                    meera.personOf(sara.id).editable shouldBe true
                    meera.personOf(sara.id).ibanEnd shouldBe "3456"
                    meera.get("/people").text shouldNotContain RIGHT_IBAN
                    visitor(Role.finance).people("q=haddad").items.shouldBeEmpty()
                    tomas
                        .colleague(Role.employee)
                        .get("/people")
                        .problem.code shouldBe ProblemCode.forbidden
                    tomas
                        .colleague(Role.manager)
                        .get("/people")
                        .problem.code shouldBe ProblemCode.forbidden
                }
            }
        }

        "somebody new in the demo has no password, in a real company one that is shown once and stored nowhere" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    visitor(Role.admin)
                        .post("/people", somebody())
                        .body<CreatedPerson>()
                        .password
                        .shouldBeNull()

                    val admin = signedIn(colleagueOfAll(Role.admin, Department.people))
                    val key = Uuid.random()
                    val first = admin.post("/people", somebody(), key).body<CreatedPerson>()
                    val password = first.password.shouldNotBeNull()
                    // The answer was lost and the app asks again: the same person, the same password.
                    admin.post("/people", somebody(), key).body<CreatedPerson>() shouldBe first
                    val stored =
                        store.read {
                            IdempotentRequestTable.selectAll().map {
                                it[IdempotentRequestTable.response]
                                    .orEmpty()
                            }
                        }
                    stored.forEach { it shouldNotContain password }
                    nobody
                        .post(
                            "/auth/sign-in",
                            SignIn("Sara.Haddad@seventhdune.example", password, Client.native),
                        ).status shouldBe
                        200
                    nobody
                        .post(
                            "/auth/sign-in",
                            SignIn("sara.haddad@seventhdune.example", "$password.", Client.native),
                        ).status shouldBe
                        401
                }
            }
        }

        "a person who cannot be is refused" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val shared = colleagueOfAll(Role.manager)
                    val tomas = visitor(Role.admin)
                    val karim = tomas.colleague(Role.employee)
                    tomas.add(somebody())

                    suspend fun problems(person: NewPerson) = tomas.post("/people", person).problem.errors
                    tomas.post("/people", somebody("SARA.Haddad@seventhdune.example")).problem.code shouldBe
                        ProblemCode.email_taken
                    tomas.post("/people", somebody("$shared@seventhdune.example")).problem.code shouldBe ProblemCode.email_taken
                    problems(somebody("a@b.example", managerId = karim.id)) shouldBe
                        listOf(FieldProblem("managerId", FieldProblemCode.not_allowed))
                    problems(somebody("a@b.example", managerId = shared)) shouldBe
                        listOf(FieldProblem("managerId", FieldProblemCode.does_not_exist))
                    problems(somebody("a@b.example", departmentId = Uuid.random())) shouldBe
                        listOf(FieldProblem("departmentId", FieldProblemCode.does_not_exist))
                    problems(somebody("a@b.example", name = "  ")) shouldBe
                        listOf(FieldProblem("name.en", FieldProblemCode.required))
                    problems(somebody("a@b.example", iban = "AE080331234567890123456")) shouldBe
                        listOf(FieldProblem("iban", FieldProblemCode.format))
                    tomas.post("/people", somebody("a@b.example", iban = null)).status shouldBe 201
                    tomas
                        .colleague(Role.finance)
                        .post("/people", somebody("c@b.example"))
                        .problem.code shouldBe
                        ProblemCode.forbidden
                }
            }
        }

        "a change holds with the next request of that person" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val meera = tomas.colleague(Role.finance)
                    meera.get("/payments").status shouldBe 200
                    val demoted = tomas.save(tomas.personOf(meera.id)) { it.copy(role = Role.employee) }.body<Person>()
                    demoted.version shouldBe 2
                    meera.get("/payments").problem.code shouldBe ProblemCode.forbidden
                    tomas.save(demoted) { it.copy(active = false) }.status shouldBe 200
                    meera.get("/me").problem.code shouldBe ProblemCode.signed_out
                    tomas
                        .save(demoted) { it.copy(active = true) }
                        .problem.details
                        ?.version shouldBe 3
                    tomas.save(tomas.personOf(meera.id)) { it.copy(active = true) }.status shouldBe 200
                    // The old device stays signed out.
                    meera.get("/me").problem.code shouldBe ProblemCode.signed_out
                }
            }
        }

        "the IBAN stays, changes or goes, as asked" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val sara = tomas.add(somebody())
                    tomas.save(sara) { it.copy(grade = Grade.consultant) }.body<Person>().ibanEnd shouldBe "3456"
                    tomas
                        .save(tomas.personOf(sara.id)) { it.copy(iban = null) }
                        .body<Person>()
                        .ibanEnd
                        .shouldBeNull()
                    tomas.save(tomas.personOf(sara.id)) { it.copy(iban = RIGHT_IBAN) }.body<Person>().ibanEnd shouldBe "3456"
                }
            }
        }

        "whoever leaves hands their people over, and managers never go round in a circle" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val noura = tomas.personOf(tomas.colleague(Role.manager).id)
                    val layla = tomas.add(somebody("layla@b.example", noura.id, Role.manager, "Layla"))
                    val omar = tomas.add(somebody("omar@b.example", layla.id, Role.employee, "Omar"))

                    // Noura under Layla, who is under Noura.
                    tomas.save(noura) { it.copy(managerId = layla.id) }.problem.errors shouldBe
                        listOf(FieldProblem("managerId", FieldProblemCode.not_allowed))
                    tomas.save(noura) { it.copy(managerId = noura.id) }.problem.code shouldBe ProblemCode.invalid

                    val refused = tomas.save(noura) { it.copy(active = false) }.problem
                    refused.code shouldBe ProblemCode.manager_needed
                    refused.details?.count shouldBe 4
                    tomas.save(noura) { it.copy(role = Role.employee) }.problem.code shouldBe ProblemCode.manager_needed
                    tomas.save(noura) { it.copy(active = false, reportsTo = omar.id) }.problem.errors shouldBe
                        listOf(FieldProblem("reportsTo", FieldProblemCode.not_allowed))
                    tomas.save(noura) { it.copy(active = false, reportsTo = noura.id) }.problem.code shouldBe ProblemCode.invalid

                    // Layla takes over. She was one of them, so she gets Noura's manager: nobody.
                    tomas.save(noura) { it.copy(active = false, reportsTo = layla.id) }.status shouldBe 200
                    managerOf(layla.id).shouldBeNull()
                    managerOf(omar.id) shouldBe layla.id
                    managerOf(tomas.id) shouldBe layla.id
                    tomas.personOf(tomas.id).version shouldBe 2
                    tomas.add(somebody("late@b.example", layla.id)).managerId shouldBe layla.id
                    tomas.post("/people", somebody("later@b.example", noura.id)).problem.code shouldBe ProblemCode.invalid

                    // One further down cannot take over the people above: Rami is under Zain, who is under Layla.
                    val zain = tomas.add(somebody("zain@b.example", layla.id, Role.manager, "Zain"))
                    val rami = tomas.add(somebody("rami@b.example", zain.id, Role.manager, "Rami"))
                    tomas.save(tomas.personOf(layla.id)) { it.copy(active = false, reportsTo = rami.id) }.problem.errors shouldBe
                        listOf(FieldProblem("reportsTo", FieldProblemCode.not_allowed))
                }
            }
        }

        "there is always an administrator, also when two of them step down at the same moment" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val tomas = visitor(Role.admin)
                    val alone = tomas.personOf(tomas.id)
                    tomas.save(alone) { it.copy(role = Role.finance) }.problem.code shouldBe ProblemCode.last_admin
                    tomas.save(alone) { it.copy(active = false) }.problem.code shouldBe ProblemCode.last_admin
                    val second = tomas.add(somebody("second@b.example", role = Role.admin))
                    val other = signedIn(second.id)
                    val replies =
                        coroutineScope {
                            listOf(
                                async { tomas.save(alone) { it.copy(role = Role.finance) } },
                                async { other.save(second) { it.copy(role = Role.finance) } },
                            ).awaitAll()
                        }
                    replies.map { it.status } shouldContainExactlyInAnyOrder listOf(200, 409)
                    replies.single { it.status == 409 }.problem.code shouldBe ProblemCode.last_admin
                }
            }
        }

        "the people of the shared company and of other visitors stay as they are" {
            TestDatabase.create().use { store ->
                service(store, replacements = emptyWorlds) {
                    val shared = colleagueOfAll()
                    val tomas = visitor(Role.admin)
                    tomas.save(tomas.personOf(shared)) { it.copy(role = Role.admin) }.problem.code shouldBe
                        ProblemCode.demo_shared
                    val stranger = visitor(Role.admin)
                    val sara = stranger.add(somebody())
                    tomas.save(sara) { it.copy(active = false) }.problem.code shouldBe ProblemCode.not_found
                    // The same address in two worlds is no problem.
                    tomas.add(somebody()).id shouldNotBe sara.id
                }
            }
        }

        "check digits of an IBAN" {
            hasRightCheckDigits("AE070331234567890123456") shouldBe true
            hasRightCheckDigits("GB82WEST12345698765432") shouldBe true
            hasRightCheckDigits("AE070331234567890123465") shouldBe false
            hasRightCheckDigits("AE700331234567890123456") shouldBe false
        }

        "a first password is long, the same for the same request, and has no letters that look alike" {
            val passwords = FirstPasswords("a secret of the server that is long enough")
            val one = passwords.of("somebody and a key")
            one shouldBe passwords.of("somebody and a key")
            one shouldNotBe passwords.of("somebody and another key")
            one shouldNotBe FirstPasswords("another secret of the server").of("somebody and a key")
            Regex("[a-km-np-z2-9]{5}(-[a-km-np-z2-9]{5}){3}").matches(one) shouldBe true
        }
    })
