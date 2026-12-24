package masroof.service.contract

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import masroof.service.api.FieldProblem
import masroof.service.api.FieldProblemCode
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * What a value of a request must look like, made from a schema of the contract. It says what is wrong in the words that the app
 * knows (`FieldProblem`), which a general validator cannot. The tests compare it with a general validator.
 */
internal sealed interface Shape {
    fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    )
}

private fun MutableList<FieldProblem>.report(
    at: String,
    code: FieldProblemCode,
    limit: Long? = null,
) {
    add(FieldProblem(at, code, limit))
}

/** A null where a value belongs is a field that was left empty; everything else is a value of another kind. */
private fun MutableList<FieldProblem>.wrongKind(
    at: String,
    value: JsonElement,
) = report(at, if (value is JsonNull) FieldProblemCode.required else FieldProblemCode.wrong_type)

internal class OrNull(
    private val shape: Shape,
) : Shape {
    override fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    ) {
        if (value !is JsonNull) shape.check(value, at, problems)
    }
}

internal class Text(
    private val shortest: Long?,
    private val longest: Long?,
    private val pattern: Regex?,
    private val format: Format?,
    private val allowed: Set<String>?,
) : Shape {
    /** The formats that the contract uses. */
    enum class Format(
        val fits: (String) -> Boolean,
    ) {
        uuid({ text -> text.length == UUID_LENGTH && runCatching { Uuid.parse(text) }.isSuccess }),
        date({ text -> text.length == DAY_LENGTH && runCatching { LocalDate.parse(text) }.isSuccess }),
        date_time({ text -> text.endsWith("Z") && runCatching { Instant.parse(text) }.isSuccess }),
        email({ text -> EMAIL.matches(text) }),
    }

    override fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    ) {
        if (value !is JsonPrimitive || !value.isString) return problems.wrongKind(at, value)
        val text = value.content
        val length = text.codePointCount(0, text.length)
        when {
            shortest != null && length < shortest -> problems.report(at, FieldProblemCode.too_short, shortest)

            longest != null && length > longest -> problems.report(at, FieldProblemCode.too_long, longest)

            allowed != null && text !in allowed -> problems.report(at, FieldProblemCode.not_allowed)

            // PostgreSQL has no room for a zero character in a text.
            '\u0000' in text -> problems.report(at, FieldProblemCode.format)

            pattern?.containsMatchIn(text) == false -> problems.report(at, FieldProblemCode.format)

            format?.fits?.invoke(text) == false -> problems.report(at, FieldProblemCode.format)
        }
    }

    private companion object {
        const val UUID_LENGTH = 36
        const val DAY_LENGTH = 10
        val EMAIL = Regex("[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+")
    }
}

internal class Whole(
    private val smallest: Long?,
    private val largest: Long?,
) : Shape {
    override fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    ) {
        val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull ?: return problems.wrongKind(at, value)
        when {
            smallest != null && number < smallest -> problems.report(at, FieldProblemCode.too_small, smallest)
            largest != null && number > largest -> problems.report(at, FieldProblemCode.too_large, largest)
        }
    }
}

internal data object Truth : Shape {
    override fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    ) {
        if ((value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull == null) problems.wrongKind(at, value)
    }
}

internal class ListOf(
    private val item: Shape,
    private val fewest: Long?,
    private val most: Long?,
    private val unique: Boolean,
) : Shape {
    override fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    ) {
        if (value !is JsonArray) return problems.wrongKind(at, value)
        if (fewest != null && value.size < fewest) problems.report(at, FieldProblemCode.too_short, fewest)
        if (most != null && value.size > most) return problems.report(at, FieldProblemCode.too_many, most)
        val seen = mutableSetOf<JsonElement>()
        value.forEachIndexed { index, element ->
            item.check(element, "$at[$index]", problems)
            if (unique && !seen.add(element)) problems.report("$at[$index]", FieldProblemCode.not_allowed)
        }
    }
}

internal class Fields(
    private val fields: Map<String, Shape>,
    private val required: Set<String>,
) : Shape {
    override fun check(
        value: JsonElement,
        at: String,
        problems: MutableList<FieldProblem>,
    ) {
        if (value !is JsonObject) return problems.wrongKind(at, value)
        for (name in required - value.keys) problems.report(at.field(name), FieldProblemCode.required)
        for ((name, element) in value) {
            val shape = fields[name]
            if (shape == null) {
                problems.report(at.field(name.take(NAME_LENGTH)), FieldProblemCode.unknown)
            } else {
                shape.check(element, at.field(name), problems)
            }
        }
    }

    private fun String.field(name: String): String = if (isEmpty()) name else "$this.$name"

    private companion object {
        const val NAME_LENGTH = 60
    }
}
