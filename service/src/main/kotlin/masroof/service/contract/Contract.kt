package masroof.service.contract

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import masroof.core.expense.Role
import masroof.service.api.FieldProblem
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings

/** Who may call an operation: `x-roles` of the contract. */
sealed interface Access {
    data object Everybody : Access

    data class SignedIn(
        val roles: Set<Role>,
    ) : Access
}

/** What an operation answers when all went well, with the first example of the contract. */
class Success(
    val status: HttpStatusCode,
    val type: ContentType?,
    val example: JsonElement?,
)

class Operation internal constructor(
    val id: String,
    val method: HttpMethod,
    /** Relative to /api, with parameters in braces, which is also how Ktor writes it. */
    val path: String,
    val access: Access,
    val success: Success,
    /** True when the request has a file in it: then its handler reads and checks the body itself. */
    val takesForm: Boolean,
    private val inPath: Fields,
    private val inQuery: Fields,
    private val queryKinds: Map<String, String?>,
    private val body: Shape?,
    val needsKey: Boolean,
) {
    val takesJson: Boolean get() = body != null

    fun checkPath(values: Map<String, String>): List<FieldProblem> =
        check(inPath, JsonObject(values.mapValues { JsonPrimitive(it.value) }))

    /** In an address everything is text, so a number or a truth value is recognised by what the contract expects. */
    fun checkQuery(values: Map<String, String>): List<FieldProblem> =
        check(inQuery, JsonObject(values.mapValues { (name, text) -> typed(text, queryKinds[name]) }))

    fun checkBody(value: JsonElement): List<FieldProblem> = body?.let { check(it, value) }.orEmpty()

    private fun check(
        shape: Shape,
        value: JsonElement,
    ): List<FieldProblem> = buildList { shape.check(value, "", this) }.take(MOST_PROBLEMS)

    private fun typed(
        text: String,
        kind: String?,
    ): JsonPrimitive =
        when (kind) {
            "integer" -> text.toLongOrNull()?.let(::JsonPrimitive)
            "boolean" -> text.toBooleanStrictOrNull()?.let(::JsonPrimitive)
            else -> null
        } ?: JsonPrimitive(text)

    private companion object {
        const val MOST_PROBLEMS = 50
    }
}

/**
 * openapi.yaml as the program uses it. The file decides which operations there are, who may call them and what a request must look
 * like; the code cannot differ from it, because it has no second list of these things.
 */
class Contract private constructor(
    /** The file as it is, for /api/openapi.yaml. */
    val text: String,
    private val document: JsonObject,
) {
    private val schemas = document.at("components", "schemas")
    private val shapes = mutableMapOf<String, Shape>()

    val operations: List<Operation> =
        document.at("paths").flatMap { (path, item) ->
            item.jsonObject.mapNotNull { (method, operation) ->
                if (method in METHODS) operation(path, method, operation.jsonObject) else null
            }
        }

    private fun operation(
        path: String,
        method: String,
        source: JsonObject,
    ): Operation {
        val parameters = source["parameters"]?.jsonArray.orEmpty().map { follow(it.jsonObject) }
        val content = source["requestBody"]?.let { follow(it.jsonObject).at("content") }
        val json = content?.get("application/json")?.jsonObject?.at("schema")
        val inQuery = parameters.filter { it.text("in") == "query" }
        return Operation(
            id = source.text("operationId"),
            method = HttpMethod(method.uppercase()),
            path = path,
            access = access(source.getValue("x-roles").jsonArray.map { it.jsonPrimitive.content }),
            success = success(source.at("responses")),
            takesForm = content != null && json == null,
            inPath = fields(parameters.filter { it.text("in") == "path" }),
            inQuery = fields(inQuery),
            queryKinds =
                inQuery.associate { parameter ->
                    parameter.text("name") to follow(parameter.at("schema"))["type"]?.jsonPrimitive?.contentOrNull
                },
            body = json?.let(::shape),
            needsKey = parameters.any { it.text("in") == "header" && it.text("name") == IDEMPOTENCY_KEY },
        )
    }

    private fun access(names: List<String>): Access =
        when (names) {
            listOf("public") -> Access.Everybody
            listOf("all") -> Access.SignedIn(Role.entries.toSet())
            else -> Access.SignedIn(names.map(Role::valueOf).toSet())
        }

    private fun success(responses: JsonObject): Success {
        val (status, response) = responses.entries.first { it.key.startsWith("2") }
        val content = follow(response.jsonObject)["content"]?.jsonObject?.entries?.firstOrNull()
        val examples = content?.value?.jsonObject
        val named =
            examples
                ?.get("examples")
                ?.jsonObject
                ?.values
                ?.firstOrNull()
                ?.jsonObject
                ?.let { follow(it) }
        return Success(
            status = HttpStatusCode.fromValue(status.toInt()),
            type = content?.key?.let(ContentType::parse),
            example = named?.get("value") ?: examples?.get("example"),
        )
    }

    private fun fields(parameters: List<JsonObject>): Fields =
        Fields(
            fields = parameters.associate { it.text("name") to shape(it.at("schema")) },
            required = parameters.filter { it["required"]?.jsonPrimitive?.booleanOrNull == true }.map { it.text("name") }.toSet(),
        )

    /** Only the part of JSON Schema that the contract uses for requests. A word that is not known here stops the start. */
    private fun shape(schema: JsonObject): Shape {
        val reference = schema["\$ref"]?.jsonPrimitive?.content
        if (reference != null) {
            val name = reference.substringAfterLast("/")
            return shapes.getOrPut(name) { shape(schemas.at(name)) }
        }
        val unknown = schema.keys - KNOWN_WORDS
        require(unknown.isEmpty()) { "the check of requests does not know $unknown" }
        val choices = schema["oneOf"]?.jsonArray
        if (choices != null) {
            val values = choices.map { it.jsonObject }.filterNot { it["type"]?.jsonPrimitive?.content == "null" }
            return OrNull(shape(values.single()))
        }
        return when (val type = schema.text("type")) {
            "object" -> {
                val parts = schema["allOf"]?.jsonArray.orEmpty().map { follow(it.jsonObject) } + schema
                Fields(
                    fields =
                        parts
                            .flatMap { it["properties"]?.jsonObject.orEmpty().entries }
                            .associate { (name, value) -> name to shape(value.jsonObject) },
                    required = parts.flatMap { it["required"]?.jsonArray.orEmpty() }.map { it.jsonPrimitive.content }.toSet(),
                )
            }

            "array" -> {
                ListOf(
                    item = shape(schema.at("items")),
                    fewest = schema.number("minItems"),
                    most = schema.number("maxItems"),
                    unique = schema["uniqueItems"]?.jsonPrimitive?.booleanOrNull == true,
                )
            }

            "string" -> {
                Text(
                    shortest = schema.number("minLength"),
                    longest = schema.number("maxLength"),
                    pattern = schema["pattern"]?.jsonPrimitive?.content?.let(::Regex),
                    format =
                        schema["format"]
                            ?.jsonPrimitive
                            ?.content
                            ?.replace('-', '_')
                            ?.let(Text.Format::valueOf),
                    allowed = schema["enum"]?.jsonArray?.map { it.jsonPrimitive.content }?.toSet(),
                )
            }

            "integer" -> {
                Whole(schema.number("minimum"), schema.number("maximum"))
            }

            "boolean" -> {
                Truth
            }

            else -> {
                error("the check of requests does not know the type $type")
            }
        }
    }

    /** The place that a reference such as #/components/parameters/Page points to. */
    private fun follow(source: JsonObject): JsonObject {
        val reference = source["\$ref"]?.jsonPrimitive?.content ?: return source
        return follow(document.at(*reference.removePrefix("#/").split("/").toTypedArray()))
    }

    companion object {
        const val IDEMPOTENCY_KEY = "Idempotency-Key"
        private const val FILE = "/openapi/openapi.yaml"
        private val METHODS = setOf("get", "post", "put", "delete")
        private val KNOWN_WORDS =
            setOf(
                "type",
                "description",
                "example",
                "default",
                "oneOf",
                "allOf",
                "properties",
                "required",
                "additionalProperties",
                "unevaluatedProperties",
                "items",
                "minItems",
                "maxItems",
                "uniqueItems",
                "minLength",
                "maxLength",
                "pattern",
                "format",
                "enum",
                "minimum",
                "maximum",
            )

        fun load(): Contract {
            val text = Contract::class.java.getResource(FILE)!!.readText()
            return Contract(text, toJson(Load(LoadSettings.builder().build()).loadFromString(text)).jsonObject)
        }

        private fun toJson(value: Any?): JsonElement =
            when (value) {
                null -> JsonNull
                is Map<*, *> -> JsonObject(value.entries.associate { (name, content) -> name.toString() to toJson(content) })
                is Iterable<*> -> JsonArray(value.map(::toJson))
                is Boolean -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                else -> JsonPrimitive(value.toString())
            }

        private fun JsonObject.at(vararg names: String): JsonObject =
            names.fold(this) { place, name -> place[name]?.jsonObject ?: error("the contract has no ${names.joinToString("/")}") }

        private fun JsonObject.text(name: String): String =
            get(name)?.jsonPrimitive?.content ?: error("the contract has no $name in $keys")

        private fun JsonObject.number(name: String): Long? = get(name)?.jsonPrimitive?.longOrNull
    }
}
