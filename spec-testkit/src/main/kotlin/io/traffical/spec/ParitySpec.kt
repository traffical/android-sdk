package io.traffical.spec

import io.traffical.core.LayerResolution
import io.traffical.core.internal.bundle.BundleParser
import io.traffical.core.internal.engine.EdgeResult
import io.traffical.core.internal.engine.Evaluation
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonWriter
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Random cases that the JavaScript engine has answered. `parity/` generates them, and a small part
 * is in the resources of this module.
 */
object ParitySpec {
    /** Cases of `parity/generate.mjs`, one per line. */
    fun decisions(): InputStream = GZIPInputStream(resource("decisions.jsonl.gz"))

    /** Cases of `parity/patterns.mjs`, one per line: `[pattern, text, whether it matches]`. */
    fun patterns(): InputStream = resource("patterns.jsonl")

    /**
     * Resolves every case in [source], and fails if one has another result. Only probabilities may
     * differ, by rounding: `exp` is not bit-identical between JavaScript engines either.
     *
     * @return the number of cases
     */
    fun checkDecisions(source: InputStream): Int {
        var count = 0
        val differences = ArrayList<String>()
        source.bufferedReader().useLines { lines ->
            for (line in lines) {
                count++
                val case = JsonReader.parse(line).asObject()
                val actual = resolve(case)
                val expected = case["expected"].asObject()
                if (!isSame(expected, actual) && differences.size < MAX_REPORTED) {
                    differences.add("line $count\n  expected ${JsonWriter.write(expected)}\n  actual   ${JsonWriter.write(actual)}")
                }
            }
        }
        if (count == 0) throw AssertionError("no cases")
        if (differences.isNotEmpty()) throw AssertionError("of $count cases, these differ:\n${differences.joinToString("\n")}")
        return count
    }

    /**
     * A bundle that has one parameter for each pattern in [source], which is `true` if its text
     * matches, and the context and the values that belong to it.
     */
    fun patternBundle(source: InputStream): SpecCaseBundle {
        val cases =
            source.bufferedReader().useLines { lines -> lines.map { JsonReader.parse(it) as List<*> }.toList() }
        val context = HashMap<String, Any?>()
        val expected = HashMap<String, Any?>()
        val parameters = ArrayList<JsonObject>()
        val layers = ArrayList<JsonObject>()
        cases.forEachIndexed { index, (pattern, text, isMatch) ->
            context["text$index"] = text
            expected["match$index"] = isMatch
            parameters += mapOf("key" to "match$index", "type" to "boolean", "default" to false, "layerId" to "layer$index")
            val policy =
                mapOf(
                    "id" to "policy$index",
                    "state" to "running",
                    "conditions" to listOf(mapOf("field" to "text$index", "op" to "regex", "value" to pattern)),
                    "allocations" to
                        listOf(mapOf("name" to "on", "bucketRange" to listOf(0, 0), "overrides" to mapOf("match$index" to true))),
                )
            layers += mapOf("id" to "layer$index", "policies" to listOf(policy))
        }
        val bundle =
            mapOf(
                "version" to "patterns",
                "hashing" to mapOf("unitKey" to "userId", "bucketCount" to 1),
                "parameters" to parameters,
                "layers" to layers,
            )
        return SpecCaseBundle(JsonWriter.write(bundle), context, expected)
    }

    private fun resource(name: String): InputStream =
        checkNotNull(ParitySpec::class.java.getResourceAsStream("/traffical-parity/$name")) { "no $name" }

    private fun isSame(
        expected: Any?,
        actual: Any?,
    ): Boolean =
        when {
            expected is Map<*, *> && actual is Map<*, *> ->
                expected.keys == actual.keys &&
                    expected.all { (key, value) ->
                        if (key == "probability") isClose(value as Double, actual[key] as Double) else isSame(value, actual[key])
                    }
            expected is List<*> && actual is List<*> ->
                expected.size == actual.size && expected.indices.all { isSame(expected[it], actual[it]) }
            else -> expected == actual
        }

    private fun isClose(
        expected: Double,
        actual: Double,
    ): Boolean = Math.abs(expected - actual) <= expected * RELATIVE_TOLERANCE

    private fun resolve(case: JsonObject): JsonObject {
        val bundle = BundleParser.parse(JsonWriter.write(case["bundle"]))
        val edgeResults = case["edgeResults"].asObject().mapValues { edgeResult(it.value.asObject()) }
        val decision =
            Evaluation
                .evaluate(bundle, case["context"].asObject(), edgeResults)
                .decide("dec_1", "2026-01-01T00:00:00.000Z", case["defaults"].asObject())
        return mapOf(
            "assignments" to decision.assignments,
            "unitKeyValue" to decision.metadata.unitKeyValue,
            "layers" to decision.metadata.layers.map(::row),
            "filteredContext" to decision.metadata.filteredContext,
            "configVersion" to decision.metadata.configVersion,
        )
    }

    private fun edgeResult(result: JsonObject) = EdgeResult(result["allocationIndex"].asInt(), result["entityId"].asString())

    private fun row(layer: LayerResolution): JsonObject =
        mapOf(
            "layerId" to layer.layerId,
            "bucket" to layer.bucket.toDouble(),
            "policyId" to layer.policyId,
            "policyKey" to layer.policyKey,
            "allocationId" to layer.allocationId,
            "allocationName" to layer.allocationName,
            "allocationKey" to layer.allocationKey,
            "unitKey" to layer.unitKey,
            "unitKeyValue" to layer.unitKeyValue,
            "probability" to layer.probability,
            "modelVersion" to layer.modelVersion,
            "attributionOnly" to if (layer.attributionOnly) true else null,
        ).filterValues { it != null }

    private const val MAX_REPORTED = 5
    private const val RELATIVE_TOLERANCE = 1e-12
}

/** A bundle, a context, and what each parameter has to be. */
class SpecCaseBundle(
    val json: String,
    val context: JsonObject,
    val expected: JsonObject,
)
