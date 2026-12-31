package io.traffical.spec

/** The part of JSON Schema draft-07 that the event schema uses. Fails on any other keyword. */
class SchemaValidator(
    private val root: JsonObject,
) {
    fun validate(value: Any?): List<String> = validate(value, root, "$")

    private fun validate(
        value: Any?,
        schema: JsonObject,
        path: String,
    ): List<String> = schema.flatMap { (keyword, rule) -> check(keyword, rule, value, schema, path) }

    private fun check(
        keyword: String,
        rule: Any?,
        value: Any?,
        schema: JsonObject,
        path: String,
    ): List<String> {
        return when (keyword) {
            in annotations -> emptyList()
            "\$ref" -> validate(value, resolve(rule.asString()), path)
            "type" -> errorIf(!hasType(value, rule.asString()), "$path is not a $rule")
            "const" -> errorIf(value != rule, "$path is not $rule")
            "enum" -> errorIf(value !in rule.asList(), "$path is not one of $rule")
            "allOf" -> rule.asList().flatMap { validate(value, it.asObject(), path) }
            "oneOf" -> {
                val matches = rule.asList().count { validate(value, it.asObject(), path).isEmpty() }
                errorIf(matches != 1, "$path matches $matches alternatives instead of 1")
            }
            "required" -> if (value !is Map<*, *>) emptyList() else (rule.asList() - value.keys).map { "$path.$it is missing" }
            "properties" -> {
                if (value !is Map<*, *>) return emptyList()
                rule.asObject().filterKeys { it in value }.flatMap { (name, item) ->
                    validate(value[name], item.asObject(), "$path.$name")
                }
            }
            "additionalProperties" -> {
                if (value !is Map<*, *> || rule == true) return emptyList()
                val declared = schema["properties"]?.asObject()?.keys.orEmpty()
                (value.keys - declared).flatMap { validate(value[it], rule.asObject(), "$path.$it") }
            }
            "items" -> (value as? List<*>).orEmpty().flatMapIndexed { index, item -> validate(item, rule.asObject(), "$path[$index]") }
            "minimum" -> errorIf(value is Double && value < rule as Double, "$path is below $rule")
            "maximum" -> errorIf(value is Double && value > rule as Double, "$path is above $rule")
            "exclusiveMinimum" -> errorIf(value is Double && value <= rule as Double, "$path is not above $rule")
            "format" -> {
                if (rule != "date-time") throw AssertionError("unsupported format $rule")
                errorIf(value is String && !DATE_TIME.matches(value), "$path is not a date-time")
            }
            else -> throw AssertionError("unsupported schema keyword $keyword")
        }
    }

    private fun resolve(reference: String): JsonObject =
        reference.removePrefix("#/").split('/').fold(root) { node, segment -> node[segment].asObject() }

    private fun hasType(
        value: Any?,
        type: String,
    ): Boolean =
        when (type) {
            "object" -> value is Map<*, *>
            "array" -> value is List<*>
            "string" -> value is String
            "boolean" -> value is Boolean
            "number" -> value is Double
            "integer" -> value is Double && value == Math.rint(value)
            else -> throw AssertionError("unsupported type $type")
        }

    private fun errorIf(
        condition: Boolean,
        message: String,
    ): List<String> = if (condition) listOf(message) else emptyList()

    private companion object {
        val annotations = setOf("\$schema", "\$id", "title", "description", "definitions")
        val DATE_TIME = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:\d{2})""")
    }
}
