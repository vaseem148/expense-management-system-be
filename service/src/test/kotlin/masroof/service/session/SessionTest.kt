package masroof.service.session

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpHeaders
import masroof.core.expense.Role
import masroof.service.TestDatabase
import masroof.service.Visitor
import masroof.service.account.Passwords
import masroof.service.api.Client
import masroof.service.api.DemoSignIn
import masroof.service.api.Me
import masroof.service.api.Permission
import masroof.service.api.ProblemCode
import masroof.service.api.RefreshRequest
import masroof.service.api.Session
import masroof.service.api.SignIn
import masroof.service.db.COMPANY_WORLD
import masroof.service.db.PersonTable
import masroof.service.service
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

class SessionTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "one click makes a world with one person for each role" {
            service(store) {
                val finance = visitor(Role.finance)
                finance.person.role shouldBe Role.finance
                val me = finance.get("/me").body<Me>()
                me.person.id shouldBe finance.id
                me.can shouldContainAll listOf(Permission.pay, Permission.decide_vat)
                me.demo.shouldNotBeNull().endsAt shouldBe clock.now() + 2.days
                finance.colleague(Role.manager).person.role shouldBe Role.manager
            }
        }

        "finance approves, an administrator only for people they lead" {
            service(store) {
                suspend fun Visitor.approves() = Permission.approve in get("/me").body<Me>().can
                visitor(Role.employee).approves() shouldBe false
                visitor(Role.manager).approves() shouldBe true
                visitor(Role.finance).approves() shouldBe true
                val admin = visitor(Role.admin)
                admin.approves() shouldBe false
                val karim = admin.colleague(Role.employee)
                store.write {
                    PersonTable.update(
                        { PersonTable.id eq karim.person.id },
                    ) { it[managerId] = admin.person.id }
                } shouldBe
                    1
                admin.approves() shouldBe true
            }
        }

        "a visitor meets nobody of another visitor's world" {
            service(store) {
                visitor(Role.employee).id shouldNotBe visitor(Role.employee).id
            }
        }

        "without a token, with a wrong one and with an old one nobody is signed in" {
            service(store) {
                nobody.get("/me").problem.code shouldBe ProblemCode.signed_out
                nobody.get("/me", mapOf(HttpHeaders.Authorization to "Bearer nonsense")).problem.code shouldBe
                    ProblemCode.signed_out
                val karim = visitor(Role.employee)
                clock.advance(15.minutes + 1.seconds)
                karim.get("/me").status shouldBe 401
            }
        }

        "the role is what the database says now, not what the token said" {
            service(store) {
                val noura = visitor(Role.manager)
                noura.get("/approvals").status shouldBe 200
                store.write { PersonTable.update({ PersonTable.id eq noura.id }) { it[role] = Role.employee } }
                noura.get("/approvals").problem.code shouldBe ProblemCode.forbidden
                store.write { PersonTable.update({ PersonTable.id eq noura.id }) { it[active] = false } }
                noura.get("/me").problem.code shouldBe ProblemCode.signed_out
            }
        }

        "a phone gets the refresh token in the answer, a browser in a cookie that no script can read" {
            service(store) {
                nobody
                    .post("/auth/demo", DemoSignIn(Role.employee, Client.native))
                    .body<Session>()
                    .refreshToken
                    .shouldNotBeNull()

                val browser = nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.web))
                browser.body<Session>().refreshToken.shouldBeNull()
                val cookie = browser.headers[HttpHeaders.SetCookie].shouldNotBeNull()
                cookie shouldContain "HttpOnly"
                cookie shouldContain "SameSite=Strict"
                cookie shouldContain "Path=/api/auth"

                val sent = mapOf(HttpHeaders.Cookie to cookie.substringBefore(";"))
                val again = nobody.post("/auth/refresh", RefreshRequest(), headers = sent)
                again.status shouldBe 200
                again.headers[HttpHeaders.SetCookie].shouldNotBeNull().substringBefore(";") shouldNotBe
                    cookie.substringBefore(";")
            }
        }

        "a refresh token changes with every use, and the one just used is good for 30 more seconds" {
            service(store) {
                val first =
                    nobody
                        .post("/auth/demo", DemoSignIn(Role.employee, Client.native))
                        .body<Session>()
                        .refreshToken
                val second = nobody.post("/auth/refresh", RefreshRequest(first)).body<Session>().refreshToken
                second shouldNotBe first
                clock.advance(29.seconds)
                nobody.post("/auth/refresh", RefreshRequest(first)).status shouldBe 200
                nobody.post("/auth/refresh", RefreshRequest(second)).status shouldBe 200
            }
        }

        "a refresh token that comes back later was stolen: the session ends for everybody who has it" {
            service(store) {
                val first =
                    nobody
                        .post("/auth/demo", DemoSignIn(Role.employee, Client.native))
                        .body<Session>()
                        .refreshToken
                val second = nobody.post("/auth/refresh", RefreshRequest(first)).body<Session>()
                clock.advance(31.seconds)
                nobody.post("/auth/refresh", RefreshRequest(first)).problem.code shouldBe ProblemCode.signed_out
                nobody.post("/auth/refresh", RefreshRequest(second.refreshToken)).problem.code shouldBe ProblemCode.signed_out
                nobody
                    .get("/me", mapOf(HttpHeaders.Authorization to "Bearer ${second.accessToken}"))
                    .problem.code shouldBe ProblemCode.signed_out
            }
        }

        "after signing out neither token is good any more, and signing out twice is no problem" {
            service(store) {
                val session = nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native)).body<Session>()
                repeat(2) { nobody.post("/auth/sign-out", RefreshRequest(session.refreshToken)).status shouldBe 204 }
                nobody.post("/auth/refresh", RefreshRequest(session.refreshToken)).status shouldBe 401
                nobody.get("/me", mapOf(HttpHeaders.Authorization to "Bearer ${session.accessToken}")).status shouldBe 401
            }
        }

        "a visit ends with its world" {
            service(store) {
                val session = nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native)).body<Session>()
                clock.advance(2.days + 1.seconds)
                nobody.post("/auth/refresh", RefreshRequest(session.refreshToken)).problem.code shouldBe ProblemCode.signed_out
            }
        }

        "real accounts sign in with a password, and five wrong ones in a row are enough" {
            service(store) {
                val email = "salma.idris@seventhdune.example"
                val hash = Passwords().hash("a long password of salma")
                store.write {
                    val department =
                        masroof.service.db.DepartmentTable
                            .selectAll()
                            .first()[masroof.service.db.DepartmentTable.id]
                    PersonTable.insert {
                        it[id] = Uuid.generateV7()
                        it[worldId] = COMPANY_WORLD
                        it[PersonTable.email] = email
                        it[name] = "Salma Idris"
                        it[nameAr] = "سلمى إدريس"
                        it[jobTitle] = "Accountant"
                        it[jobTitleAr] = "محاسبة"
                        it[role] = Role.finance
                        it[grade] = masroof.core.expense.Grade.consultant
                        it[departmentId] = department
                        it[passwordHash] = hash
                        it[createdAt] = clock.now()
                    }
                }
                val right =
                    nobody.post(
                        "/auth/sign-in",
                        SignIn(" Salma.Idris@seventhdune.example".trim(), "a long password of salma", Client.native),
                    )
                right
                    .body<Session>()
                    .me.demo
                    .shouldBeNull()
                repeat(5) {
                    nobody.post("/auth/sign-in", SignIn(email, "wrong", Client.native)).problem.code shouldBe
                        ProblemCode.wrong_credentials
                }
                val refused = nobody.post("/auth/sign-in", SignIn(email, "a long password of salma", Client.native))
                refused.problem.code shouldBe ProblemCode.too_many_requests
                refused.headers[HttpHeaders.RetryAfter].shouldNotBeNull()
                nobody
                    .post("/auth/sign-in", SignIn("nobody@seventhdune.example", "wrong", Client.native))
                    .problem.code shouldBe ProblemCode.wrong_credentials
                clock.advance(15.minutes)
                nobody.post("/auth/sign-in", SignIn(email, "a long password of salma", Client.native)).status shouldBe 200
            }
        }

        "a whole office may look at the demo, but one address does not fill it" {
            service(TestDatabase.create()) {
                val codes = List(31) { nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native)).status }
                codes.dropLast(1).toSet() shouldBe setOf(200)
                codes.last() shouldBe 429
                clock.advance(1.hours)
                nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native)).status shouldBe 200
            }
        }

        "a page of somebody else gets no session, and without the demo there is no demo door" {
            service(store) {
                val stranger = mapOf(HttpHeaders.Origin to "https://masroof.example.org")
                nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.web), headers = stranger).problem.code shouldBe
                    ProblemCode.forbidden
            }
            service(store, settings = mapOf("DEMO" to "false")) {
                nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.web)).problem.code shouldBe ProblemCode.demo_off
            }
        }

        "the log line of a session has no token in it" {
            service(store) {
                val session = nobody.post("/auth/demo", DemoSignIn(Role.employee, Client.native)).body<Session>()
                listOf(session.toString()) shouldContain "Session(person=${session.me.person.id})"
            }
        }
    })
