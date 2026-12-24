package masroof.service.http

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import masroof.core.expense.Role
import masroof.service.ContractCheck
import masroof.service.TestDatabase
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import masroof.service.api.Health
import masroof.service.api.HealthStatus
import masroof.service.api.ProblemCode
import masroof.service.api.PublicConfig
import masroof.service.api.Reference
import masroof.service.service

class ServerTest :
    StringSpec({
        val store = TestDatabase.create()
        afterSpec { store.close() }

        "health, settings and lists are there" {
            service(store) {
                nobody.get("/health").body<Health>().status shouldBe HealthStatus.ok
                val config = nobody.get("/config").body<PublicConfig>()
                config.today.toString() shouldBe "2026-12-24"
                config.demoRoles shouldBe Role.entries
                val reference = visitor(Role.employee).get("/reference").body<Reference>()
                reference.categories.size shouldBe 15
                reference.categories.single { !it.allowed }.code shouldBe "fine"
                reference.departments.size shouldBe 6
                reference.samples.size shouldBe 8
            }
        }

        "every operation answers as the contract says, also those that nobody has written yet" {
            service(store) {
                val open = koin.get<Operations>().open.toSet()
                val admin = visitor(Role.admin)
                for (operation in ContractCheck.operations.filter { it.id in open }) {
                    val path = operation.path.replace(Regex("\\{(\\w+)}")) { examplesInPath.getValue(it.groupValues[1]) }
                    val query = if (operation.method == "delete" && operation.id != "deleteReceipt") "?version=1" else ""
                    val body =
                        ContractCheck.examples
                            .firstOrNull {
                                it.name.startsWith(
                                    "${operation.id} requestBody",
                                )
                            }?.value
                            ?.toString()
                    val reply =
                        when (operation.method) {
                            "get" -> admin.get(path + query)
                            "delete" -> admin.delete(path + query)
                            "put" -> admin.put(path, body.orEmpty())
                            else -> admin.post(path, body ?: "{}")
                        }
                    withClue(operation.id) { (reply.status in 200..299) shouldBe true }
                }
            }
        }

        "an answer that has not changed is sent once" {
            service(store) {
                val karim = visitor(Role.employee)
                val first = karim.get("/reference")
                val tag = first.headers[HttpHeaders.ETag].shouldNotBeNull()
                val second = karim.get("/reference", mapOf(HttpHeaders.IfNoneMatch to tag))
                second.status shouldBe 304
                second.bytes.size shouldBe 0
                karim.get("/reference", mapOf(HttpHeaders.IfNoneMatch to "\"another\"")).status shouldBe 200
            }
        }

        "roles are those of the contract" {
            service(store) {
                visitor(Role.employee).get("/people").problem.code shouldBe ProblemCode.forbidden
                visitor(Role.manager).get("/payments").problem.code shouldBe ProblemCode.forbidden
                visitor(Role.finance).get("/payments").status shouldBe 200
            }
        }

        "a request that is not what the contract asks for gets the reason" {
            service(store) {
                val karim = visitor(Role.employee)
                karim
                    .get("/expenses?limit=101&colour=red")
                    .problem.errors
                    .shouldNotBeNull() shouldContainExactly
                    listOf(
                        FieldProblem("limit", FieldProblemCode.too_large, 100),
                        FieldProblem("colour", FieldProblemCode.unknown),
                    )
                karim.get("/claims/7").problem.errors shouldBe listOf(FieldProblem("id", FieldProblemCode.format))
                karim.post("/claims", "{\"title\":").problem.code shouldBe ProblemCode.bad_request
                karim.post("/claims", "{}").problem.code shouldBe ProblemCode.invalid
                karim.get("/nothing/here").status shouldBe 404
                val without =
                    send(HttpMethod.Post, "/claims", "{\"title\":\"A\",\"expenseIds\":[]}", karim.token, null, emptyMap())
                without.problem.errors shouldBe listOf(FieldProblem("Idempotency-Key", FieldProblemCode.required))
                val large = "{\"title\":\"${"x".repeat(300_000)}\",\"expenseIds\":[]}"
                karim.post("/claims", large).problem.code shouldBe ProblemCode.too_large
            }
        }

        "a problem has the number under which it stands in the log" {
            service(store) {
                val reply = nobody.get("/me", mapOf(HttpHeaders.XRequestId to "visit-from-a-test"))
                reply.problem.requestId shouldBe "visit-from-a-test"
                reply.headers[HttpHeaders.ContentType].shouldNotBeNull() shouldContain "application/problem+json"
            }
        }

        "the contract can be read as a page, and everything the page asks for is there" {
            service(store) {
                val page = client.get("/api/docs").bodyAsText()
                val files = Regex("(?:href|src)=\"([^\"]+)\"").findAll(page).map { it.groupValues[1] }.toList()
                files.size shouldBe 3
                for (file in files + "openapi.yaml") withClue(file) { client.get("/api/$file").status shouldBe HttpStatusCode.OK }
            }
        }

        "long answers are compressed" {
            service(store) {
                val reply = visitor(Role.employee).get("/reference", mapOf(HttpHeaders.AcceptEncoding to "gzip"))
                reply.headers[HttpHeaders.ContentEncoding] shouldBe "gzip"
                reply.text shouldContain "client_meal"
            }
        }
    }) {
    private companion object {
        val examplesInPath =
            mapOf(
                "id" to "01a2a7ec-2200-7000-8000-000000000501",
                "departmentId" to "01a2a7ec-2200-7000-8000-000000000201",
                "month" to "2026-12",
                "quarter" to "2026-Q4",
                "code" to "over_limit",
                "sample" to "hotel",
            )
    }
}
