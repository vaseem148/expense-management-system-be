package masroof.service.session

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpHeaders
import masroof.core.expense.Grade
import masroof.core.expense.Role
import masroof.service.Reply
import masroof.service.ServiceScope
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.account.Passwords
import masroof.service.api.Client
import masroof.service.api.DemoSignIn
import masroof.service.api.FieldProblemCode
import masroof.service.api.PasswordChange
import masroof.service.api.ProblemCode
import masroof.service.api.RefreshRequest
import masroof.service.api.Session
import masroof.service.api.SignIn
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.DepartmentTable
import masroof.service.db.PersonTable
import masroof.service.db.WorldKind
import masroof.service.db.WorldTable
import masroof.service.isFine
import masroof.service.service
import masroof.service.shouldComplain
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid

private const val PASSWORD = "a long password of salma"

/** Real accounts: people of the company itself, who sign in with a password. */
class SignInTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "twelve people of one office may sign in one after the other" {
            service(store) {
                val email = account()
                repeat(12) { signIn(email).isFine() }
            }
        }

        "after ten wrong passwords an address has to wait, and only this address" {
            service(store) {
                val email = account()
                repeat(10) { signIn("person$it@seventhdune.example", "wrong", "203.0.113.7").status shouldBe 401 }
                signIn(email, PASSWORD, "203.0.113.7").problem.code shouldBe ProblemCode.too_many_requests
                signIn(email, PASSWORD, "203.0.113.8").isFine()
                clock.advance(15.minutes)
                signIn(email, PASSWORD, "203.0.113.7").isFine()
            }
        }

        "nobody can keep somebody else out by typing wrong passwords" {
            service(store) {
                val email = account()
                repeat(3) { house -> repeat(6) { signIn(email, "wrong", "198.51.100.$house") } }
                signIn(email, PASSWORD, "203.0.113.9").isFine()
            }
        }

        "all addresses of one IPv6 network count as one" {
            service(store) {
                repeat(10) { signIn("person$it@seventhdune.example", "wrong", "2001:db8:7:1::${it + 1}").status shouldBe 401 }
                signIn("person@seventhdune.example", "wrong", "2001:db8:7:1:ffff::1").status shouldBe 429
                signIn("person@seventhdune.example", "wrong", "2001:db8:7:2::1").status shouldBe 401
            }
        }

        "without a proxy in front, an address that somebody writes into a header counts for nothing" {
            service(TestDatabase.create(), settings = mapOf("TRUSTED_PROXIES" to "0")) {
                val codes = List(11) { signIn("person$it@seventhdune.example", "wrong", "203.0.113.$it").status }
                codes.last() shouldBe 429
            }
        }

        "somebody who was switched off is refused like somebody who does not exist" {
            service(store) {
                val email = account()
                store.write { PersonTable.update({ PersonTable.email eq email }) { it[active] = false } }
                signIn(email).problem.code shouldBe ProblemCode.wrong_credentials
                signIn("nobody@seventhdune.example").problem.code shouldBe ProblemCode.wrong_credentials
            }
        }

        "the e-mail of a visitor opens nothing" {
            service(store) {
                val karim = visitor(Role.employee)
                val hash = Passwords().hash(PASSWORD)
                store.write { PersonTable.update({ PersonTable.id eq karim.id }) { it[passwordHash] = hash } }
                signIn("karim.osman@seventhdune.example").problem.code shouldBe ProblemCode.wrong_credentials
            }
        }

        "the first administrator comes from the settings, and only as long as there is none" {
            service(TestDatabase.create(), settings = admin("tomas@seventhdune.example")) {
                signIn("tomas@seventhdune.example", "wrong").problem.code shouldBe ProblemCode.wrong_credentials
                val session = signIn(" Tomas@SeventhDune.example ".trim()).isFine().body<Session>()
                session.me.person.role shouldBe Role.admin
                // Somebody changes the settings later: that is no way in.
                service(store, settings = admin("intruder@seventhdune.example")) {
                    signIn("intruder@seventhdune.example").problem.code shouldBe ProblemCode.wrong_credentials
                    signIn("tomas@seventhdune.example").isFine()
                }
            }
        }

        "a new password ends the other sessions and not this one" {
            service(store) {
                val email = account()
                val here = signedIn(email)
                val elsewhere = signIn(email).body<Session>()

                here.put("/me/password", PasswordChange(current = "wrong", next = "another long password")).problem.code shouldBe
                    ProblemCode.wrong_credentials
                here
                    .put(
                        "/me/password",
                        PasswordChange(PASSWORD, "eleven char"),
                    ).shouldComplain("next", FieldProblemCode.too_short)
                here.put("/me/password", PasswordChange(PASSWORD, "twelve chars")).status shouldBe 204

                here.get("/me").status shouldBe 200
                nobody.post("/auth/refresh", RefreshRequest(elsewhere.refreshToken)).status shouldBe 401
                nobody.get("/me", mapOf(HttpHeaders.Authorization to "Bearer ${elsewhere.accessToken}")).status shouldBe 401
                signIn(email).problem.code shouldBe ProblemCode.wrong_credentials
                signIn(email, "twelve chars").isFine()
            }
        }

        "whoever finds an open computer cannot try passwords for long" {
            service(store) {
                val here = signedIn(account())
                val tries = List(6) { here.put("/me/password", PasswordChange("wrong $it", "another long password")).status }
                tries shouldBe listOf(401, 401, 401, 401, 401, 429)
            }
        }

        "people of the demo have no password" {
            service(store) {
                val noura = visitor(Role.manager)
                noura.put("/me/password", PasswordChange("whatever it was", "another long password")).problem.code shouldBe
                    ProblemCode.demo_shared
            }
        }

        "a demo that is full says when there is room again" {
            val full = TestDatabase.create()
            service(full) {
                val now = clock.now()
                full.write {
                    WorldTable.batchInsert(0L until SignIns.MOST_WORLDS) { number ->
                        this[WorldTable.id] = Uuid.generateV7()
                        this[WorldTable.kind] = WorldKind.visitor
                        this[WorldTable.createdAt] = now
                        this[WorldTable.endsAt] = now + 3.hours + number.toInt().minutes
                    }
                }
                val refused = nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native))
                refused.problem.code shouldBe ProblemCode.too_many_requests
                refused.problem.details
                    .shouldNotBeNull()
                    .seconds shouldBe 3 * 60 * 60
                full.write { WorldTable.deleteWhere { endsAt eq now + 3.hours } }
                nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native)).isFine()
            }
        }

        "an address and what counts for it" {
            networkOf("203.0.113.7") shouldBe "203.0.113.7"
            networkOf("2001:db8:7:1::1") shouldBe networkOf("2001:DB8:7:1:ffff:1:2:3")
            networkOf("2001:db8:7:1::1%eth0") shouldBe networkOf("2001:db8:7:1::1")
            // An IPv4 address that a server with IPv6 shows in its own way.
            networkOf("::ffff:203.0.113.7") shouldBe "::ffff:203.0.113.7"
            networkOf("not:an:address") shouldBe "not:an:address"
        }
    })

private fun admin(email: String) = mapOf("FIRST_ADMIN_EMAIL" to email, "FIRST_ADMIN_PASSWORD" to PASSWORD)

/** Somebody of the company itself, with [PASSWORD]. */
private suspend fun ServiceScope.account(): String {
    val email = "salma.${Uuid.random().toString().take(8)}@seventhdune.example"
    val hash = Passwords().hash(PASSWORD)
    store.write {
        PersonTable.insert {
            it[id] = Uuid.generateV7()
            it[worldId] = COMPANY_WORLD
            it[PersonTable.email] = email
            it[name] = "Salma Idris"
            it[nameAr] = "سلمى إدريس"
            it[jobTitle] = "Accountant"
            it[jobTitleAr] = "محاسبة"
            it[role] = Role.finance
            it[grade] = Grade.consultant
            it[departmentId] =
                DepartmentTable.select(DepartmentTable.id).where { DepartmentTable.code eq "FIN" }.single()[DepartmentTable.id]
            it[passwordHash] = hash
            it[createdAt] = clock.now()
        }
    }
    return email
}

private suspend fun ServiceScope.signIn(
    email: String,
    password: String = PASSWORD,
    address: String? = null,
): Reply =
    nobody.post(
        "/auth/sign-in",
        SignIn(email, password, Client.native),
        headers = address?.let { mapOf(HttpHeaders.XForwardedFor to it) }.orEmpty(),
    )

private suspend fun ServiceScope.signedIn(email: String): Visitor {
    val session = signIn(email).isFine().body<Session>()
    return Visitor(this, session.accessToken, session.me)
}
