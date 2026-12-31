package io.traffical.core.internal.bundle

import io.traffical.core.InternalTrafficalApi
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonSyntaxException
import io.traffical.core.internal.number.Numbers

/** Why a bundle was rejected. The message names the offending node, never its value. */
@InternalTrafficalApi
public class BundleRejectedException(
    public val path: String,
    public val reason: String,
) : Exception(if (path.isEmpty()) reason else "$path: $reason")

/**
 * Parses and validates a config bundle.
 *
 * There is one rule: a bundle is accepted whole or rejected whole. A half-applied bundle would put
 * units into the wrong buckets without any sign of it, which is worse than keeping the last good
 * one. The checks cover every field that resolution depends on. They leave out the ones where any
 * JSON value is legal, such as parameter defaults, overrides and condition operands.
 */
@InternalTrafficalApi
public object BundleParser {
    private const val MAX_LENGTH = 4_000_000
    private const val MAX_VALUES = 500_000

    /** @throws BundleRejectedException if [text] is not JSON or not a usable bundle. */
    public fun parse(text: String): ConfigBundle {
        // Far above any real config. Parsing something huge could take all the memory of the app.
        if (text.length > MAX_LENGTH) throw BundleRejectedException("", "longer than $MAX_LENGTH characters")
        val root =
            try {
                JsonReader.parse(text, MAX_VALUES)
            } catch (e: JsonSyntaxException) {
                throw BundleRejectedException("", "invalid JSON: ${e.message}")
            }
        return parseBundle(Node("", root).asObject())
    }

    private fun parseBundle(bundle: ObjectNode): ConfigBundle {
        val hashing = bundle.child("hashing").asObject()
        return ConfigBundle(
            version = bundle.stringOrNull("version"),
            unitKey = hashing.child("unitKey").asNonEmptyString(),
            bucketCount = parseBucketCount(hashing.child("bucketCount")),
            parameters = bundle.child("parameters").asArray().map(::parseParameter),
            layers = bundle.child("layers").asArray().map(::parseLayer),
            entityState = parseEntityState(bundle.values["entityState"]),
            suggestedRefreshMs = Numbers.refreshHintMs(bundle.values["suggestedRefreshMs"] as? Double),
        )
    }

    private fun parseBucketCount(node: Node): Int {
        val count = Numbers.safeIntegerOrNull(node.value)
        if (count == null || count < 1 || count > Int.MAX_VALUE) node.reject("not an integer within 1..2^31-1")
        return count.toInt()
    }

    private fun parseParameter(node: Node): Parameter {
        val parameter = node.asObject()
        if ("default" !in parameter.values) parameter.child("default").reject("missing")
        return Parameter(
            key = parameter.child("key").asNonEmptyString(),
            layerId = parameter.child("layerId").asNonEmptyString(),
            defaultValue = usableValue(parameter.values["default"]),
        )
    }

    private fun parseLayer(node: Node): Layer {
        val layer = node.asObject()
        return Layer(
            id = layer.child("id").asNonEmptyString(),
            unitKey = if ("unitKey" in layer.values) layer.child("unitKey").asString() else null,
            policies = layer.child("policies").asArray().map(::parsePolicy),
        )
    }

    private fun parsePolicy(node: Node): Policy {
        val policy = node.asObject()
        return Policy(
            id = policy.child("id").asNonEmptyString(),
            key = policy.stringOrNull("key"),
            // Any state this SDK does not know counts as not running.
            isRunning = policy.child("state").asNonEmptyString() == "running",
            isAdaptive = policy.values["kind"] == "adaptive",
            allocations = policy.child("allocations").asArray().map(::parseAllocation),
            conditions = if (policy.values["conditions"] == null) emptyList() else parseConditions(policy.child("conditions")),
            eligibleBuckets = policy.values["eligibleBucketRange"]?.let(::parseEligibility),
            loggedContextFields = strings((policy.values["contextLogging"] as? Map<*, *>)?.get("allowedFields")).orEmpty(),
            contextualModel = (policy.values["contextualModel"] as? Map<*, *>)?.let(::parseContextualModel),
            entityConfig = (policy.values["entityConfig"] as? Map<*, *>)?.let(::parseEntityConfig),
        )
    }

    private fun parseAllocation(node: Node): Allocation {
        val allocation = node.asObject()
        val overrides = if ("overrides" in allocation.values) allocation.child("overrides").asObject().values else emptyMap()
        return Allocation(
            id = allocation.stringOrNull("id"),
            key = allocation.stringOrNull("key"),
            name = allocation.child("name").asNonEmptyString(),
            buckets = parseRange(allocation.child("bucketRange")),
            overrides = overrides.filterValues { usableValue(it) !== ABSENT },
        )
    }

    private fun parseRange(node: Node): BucketRange {
        val bounds = boundsOf(node.value) ?: node.reject("not a [start, end] pair")
        val start = Numbers.safeIntegerOrNull(bounds[0])
        val end = Numbers.safeIntegerOrNull(bounds[1])
        if (start == null || end == null) node.reject("bounds are not integers")
        if (start < 0 || end < start) node.reject("bounds are negative or inverted")
        return BucketRange(start, end)
    }

    /**
     * Never rejects anything: the specification only limits the ranges of allocations, and one odd
     * policy must not cost the app all of its config. A missing bound does not limit, and an
     * inverted range includes nobody, as in the other SDKs.
     */
    private fun parseEligibility(value: Any): Eligibility {
        val bounds = boundsOf(value)
        return Eligibility(start = Numbers.finiteOrNull(bounds?.get(0)), end = Numbers.finiteOrNull(bounds?.get(1)))
    }

    /** Accepts `[start, end]`, and `{"start": …, "end": …}`, which some producers write. */
    private fun boundsOf(value: Any?): List<Any?>? =
        when {
            value is List<*> && value.size == 2 -> value
            value is Map<*, *> -> listOf(value["start"], value["end"])
            else -> null
        }

    private fun parseConditions(node: Node): List<Condition> = node.asArray().map(::parseCondition)

    private fun parseCondition(node: Node): Condition {
        val condition = node.asObject()
        return Condition(
            field = condition.child("field").asNonEmptyString(),
            operator = condition.child("op").asNonEmptyString(),
            value = if ("value" in condition.values) usableValue(condition.values["value"]) else ABSENT,
            values = condition.values["values"] as? List<Any?>,
        )
    }

    /** A model without usable core numbers counts as "not trained yet": bucket ranges apply. */
    private fun parseContextualModel(model: Map<*, *>): ContextualModel? {
        val coefficients = LinkedHashMap<String, Coefficients>()
        for ((allocationKey, value) in model["coefficients"] as? Map<*, *> ?: return null) {
            coefficients[allocationKey as String] = parseCoefficients(value as? Map<*, *> ?: continue)
        }
        return ContextualModel(
            gamma = Numbers.finiteOrNull(model["gamma"]) ?: return null,
            probabilityFloor = Numbers.finiteOrNull(model["actionProbabilityFloor"]) ?: return null,
            defaultScore = Numbers.finiteOrNull(model["defaultAllocationScore"]) ?: return null,
            coefficients = coefficients,
            version = model["generatedAt"] as? String ?: model["modelVersion"] as? String,
        )
    }

    private fun parseCoefficients(coefficients: Map<*, *>): Coefficients =
        Coefficients(
            intercept = Numbers.finiteOrNull(coefficients["intercept"]) ?: 0.0,
            numeric =
                objects(coefficients["numeric"]).mapNotNull { item ->
                    NumericCoefficient(
                        key = item["key"] as? String ?: return@mapNotNull null,
                        coefficient = Numbers.finiteOrNull(item["coef"]) ?: return@mapNotNull null,
                        missing = Numbers.finiteOrNull(item["missing"]) ?: 0.0,
                    )
                },
            categorical =
                objects(coefficients["categorical"]).mapNotNull { item ->
                    CategoricalCoefficient(
                        key = item["key"] as? String ?: return@mapNotNull null,
                        values = finiteValues(item["values"] as? Map<*, *> ?: return@mapNotNull null),
                        missing = Numbers.finiteOrNull(item["missing"]) ?: 0.0,
                    )
                },
        )

    private fun parseEntityConfig(config: Map<*, *>): EntityConfig? {
        val mode = config["resolutionMode"]
        if (mode != "bundle" && mode != "edge") return null
        return EntityConfig(
            entityKeys = strings(config["entityKeys"]) ?: return null,
            isResolvedAtEdge = mode == "edge",
            dynamicCountKey = (config["dynamicAllocations"] as? Map<*, *>)?.get("countKey") as? String,
        )
    }

    private fun parseEntityState(value: Any?): Map<String, EntityState> {
        val result = LinkedHashMap<String, EntityState>()
        for ((policyId, state) in value as? Map<*, *> ?: return emptyMap()) {
            if (state !is Map<*, *>) continue
            val entities = LinkedHashMap<String, DoubleArray>()
            for ((entityId, weights) in state["entities"] as? Map<*, *> ?: emptyMap<Any?, Any?>()) {
                entities[entityId as String] = parseWeights(weights) ?: continue
            }
            result[policyId as String] = EntityState(parseWeights(state["_global"]), entities)
        }
        return result
    }

    /** `null` unless every weight is a finite number: weights are positional, so none can be left out. */
    private fun parseWeights(value: Any?): DoubleArray? {
        val weights = (value as? Map<*, *>)?.get("weights") as? List<*> ?: return null
        return DoubleArray(weights.size) { Numbers.finiteOrNull(weights[it]) ?: return null }
    }

    private fun finiteValues(values: Map<*, *>): Map<String, Double> {
        val result = LinkedHashMap<String, Double>()
        for ((key, value) in values) result[key as String] = Numbers.finiteOrNull(value) ?: continue
        return result
    }

    private fun objects(value: Any?): List<Map<*, *>> = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

    /** The list, or `null` if [value] is not an array of strings. */
    private fun strings(value: Any?): List<String>? {
        val list = value as? List<*> ?: return null
        return list.map { it as? String ?: return null }
    }

    /** A number outside the double range is treated as if the field were absent. */
    private fun usableValue(value: Any?): Any? = if (value is Double && Numbers.finiteOrNull(value) == null) ABSENT else value

    private class Node(
        val path: String,
        val value: Any?,
    ) {
        fun reject(reason: String): Nothing = throw BundleRejectedException(path, reason)

        @Suppress("UNCHECKED_CAST")
        fun asObject(): ObjectNode = ObjectNode(path, value as? Map<String, Any?> ?: reject("missing or not an object"))

        fun asArray(): List<Node> {
            val items = value as? List<*> ?: reject("missing or not an array")
            return items.mapIndexed { index, item -> Node("$path[$index]", item) }
        }

        fun asString(): String = value as? String ?: reject("not a string")

        fun asNonEmptyString(): String = (value as? String)?.takeIf { it.isNotEmpty() } ?: reject("missing or not a non-empty string")
    }

    private class ObjectNode(
        val path: String,
        val values: Map<String, Any?>,
    ) {
        fun child(name: String): Node = Node(if (path.isEmpty()) name else "$path.$name", values[name])

        fun stringOrNull(name: String): String? = values[name] as? String
    }
}
