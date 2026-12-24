package masroof.service

import com.networknt.org.apache.commons.validator.routines.DomainValidator
import com.networknt.org.apache.commons.validator.routines.EmailValidator
import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaLocation
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.dialect.Dialect
import com.networknt.schema.dialect.Dialects
import com.networknt.schema.format.EmailFormat
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import tools.jackson.databind.JsonNode
import tools.jackson.dataformat.yaml.YAMLMapper

/**
 * The contract as the tests use it, read by a general validator and not by the code that is tested. Every answer that a test receives
 * goes through [problems], so an answer that differs from openapi.yaml fails a test, whatever the test was looking for.
 */
object ContractCheck {
    data class Operation(
        val id: String,
        val method: String,
        val path: String,
    ) {
        private val parts = path.split("/")

        fun fits(given: List<String>): Boolean =
            given.size == parts.size && parts.zip(given).all { (part, value) -> part.startsWith("{") || part == value }

        /** `/payments/ready` is meant before `/payments/{id}`. */
        val openParts: Int = parts.count { it.startsWith("{") }
    }

    /** An example of the contract with the place of the schema that it has to fit. */
    data class Example(
        val name: String,
        val schemaPointer: String,
        /** The name of that schema, such as `Claim`. */
        val schema: String,
        val value: JsonNode,
    )

    private const val FILE = "openapi/openapi.yaml"
    private val methods = setOf("get", "post", "put", "patch", "delete")

    private val document: JsonNode by lazy {
        YAMLMapper().readTree(ContractCheck::class.java.getResourceAsStream("/$FILE"))
    }

    /** The validator knows the real top-level domains only. Ours end in `.example`, which is kept free for made-up addresses (RFC 2606). */
    private val email =
        EmailFormat(
            EmailValidator(
                false,
                false,
                DomainValidator.getInstance(
                    false,
                    listOf(DomainValidator.Item(DomainValidator.ArrayType.GENERIC_PLUS, "example")),
                ),
            ),
        )
    private val registry = SchemaRegistry.withDefaultDialect(Dialect.builder(Dialects.getDraft202012()).format(email).build())

    /** All operations, with paths relative to /api and parameters in braces. */
    val operations: List<Operation> by lazy {
        document.get("paths").properties().flatMap { (path, item) ->
            item
                .properties()
                .filter { it.key in methods }
                .map { (method, operation) -> Operation(operation.get("operationId").asString(), method, path) }
        }
    }

    /** What is wrong with this answer; empty when the contract allows it. */
    fun problems(
        method: HttpMethod,
        path: String,
        reply: Reply,
    ): List<String> {
        val name = method.value.lowercase()
        val parts = path.split("/")
        val operation =
            operations.filter { it.method == name && it.fits(parts) }.minByOrNull(Operation::openParts)
                ?: return if (reply.status == 404) emptyList() else listOf("$name $path is not in the contract")
        val type = reply.headers[HttpHeaders.ContentType]?.substringBefore(";")
        return problems(operation, reply.status, type, reply.text)
    }

    private fun problems(
        operation: Operation,
        status: Int,
        type: String?,
        body: String,
    ): List<String> {
        val where = "${operation.method} ${operation.path} $status"
        val responses = "/paths/${operation.path.escaped()}/${operation.method}/responses"
        // `default` is the answer for problems, not for a success that nobody has written down.
        val names = listOfNotNull(status.toString(), "default".takeIf { status >= 400 })
        val pointer =
            names.map { "$responses/$it" }.firstOrNull { !document.at(it).isMissingNode }
                ?: return listOf("$where: this status is not in the contract")
        val content = "${resolve(pointer)}/content"
        if (document.at(content).isMissingNode) return if (body.isEmpty()) emptyList() else listOf("$where: there is a body")
        if (type == null ||
            document.at("$content/${type.escaped()}").isMissingNode
        ) {
            return listOf("$where: $type is not in the contract")
        }
        if (!type.endsWith("json")) return emptyList()
        return problems("$content/${type.escaped()}/schema", body).map { "$where $it" }
    }

    /** What a general validator says about a JSON text and the schema at this place of the contract. */
    fun problems(
        schemaPointer: String,
        json: String,
    ): List<String> =
        registry
            .getSchema(SchemaLocation.of("classpath:$FILE#$schemaPointer"))
            .validate(json, InputFormat.JSON) { context -> context.executionConfig { it.formatAssertionsEnabled(true) } }
            .map { "${it.instanceLocation}: ${it.message}" }

    /** Every example of a request or an answer in JSON. */
    val examples: List<Example> by lazy {
        operations.flatMap { operation ->
            val at = "/paths/${operation.path.escaped()}/${operation.method}"
            val responses = document.at("$at/responses").properties().map { "$at/responses/${it.key}" }
            (responses + "$at/requestBody").flatMap { place ->
                val content = "${resolve(place)}/content"
                document
                    .at(content)
                    .properties()
                    .filter { it.key.endsWith("json") }
                    .flatMap { (type, body) ->
                        val named =
                            body
                                .path("examples")
                                .properties()
                                .map {
                                    it.key to
                                        document.at(
                                            "${resolve("$content/${type.escaped()}/examples/${it.key}")}/value",
                                        )
                                }
                        val single = body.path("example").takeUnless { it.isMissingNode }?.let { "example" to it }
                        (named + listOfNotNull(single)).map { (name, value) ->
                            val schema = "$content/${type.escaped()}/schema"
                            Example(
                                name = "${operation.id} ${place.substringAfterLast("/")} $name",
                                schemaPointer = schema,
                                schema = document.at("$schema/\$ref").asString().substringAfterLast("/"),
                                value = value,
                            )
                        }
                    }
            }
        }
    }

    /** Follows a reference such as #/components/responses/NotFound. */
    private fun resolve(pointer: String): String {
        val reference = document.at("$pointer/\$ref")
        return if (reference.isMissingNode) pointer else reference.asString().removePrefix("#")
    }

    private fun String.escaped(): String = replace("~", "~0").replace("/", "~1")
}
