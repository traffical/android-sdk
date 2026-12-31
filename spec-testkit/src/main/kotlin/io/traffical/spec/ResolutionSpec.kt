package io.traffical.spec

import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution
import io.traffical.core.internal.hash.AssignmentHash

/** The `expected_*.json` fixtures: a bundle, a context, and what they must resolve to. */
class ResolutionSpec(
    private val subject: SpecSubject,
) {
    fun cases(): List<SpecCase> =
        files().flatMap { file ->
            val fixture = SpecFixtures.json(file)
            fixture.requireKnownKeys(file, "description", "comment", "bundle", "entityWeights", "testCases")
            val bundleFile = fixture["bundle"].asString()
            val entityWeights = (fixture["entityWeights"] as? String)?.let(SpecFixtures::json)
            val cases = fixture["testCases"].asList()
            if (cases.isEmpty()) throw AssertionError("$file has no test cases")
            cases.map { case ->
                val testCase = case.asObject()
                SpecCase(file, testCase["name"].asString()) { run(testCase, bundleFile, entityWeights) }
            }
        }

    private fun run(
        testCase: JsonObject,
        bundleFile: String,
        entityWeights: JsonObject?,
    ) {
        testCase.requireKnownKeys(
            "test case",
            "name",
            "comment",
            "context",
            "defaults",
            "request",
            "edgeResults",
            "expectedAssignments",
            "expectedHashing",
            "expectedLayers",
            "expectedScoring",
            "expectedAllocation",
            "expectedPolicies",
            "expectedEdgeResults",
        )
        val bundle = SpecFixtures.json(bundleFile)
        val request = testCase["request"]?.asObject()
        request?.requireKnownKeys("request", "context", "parameters")
        val context = (testCase["context"] ?: request?.get("context")).asObject()
        val edgeResults =
            testCase["edgeResults"]?.asList()?.map { it.asObject() }
                ?: entityWeights?.let { EdgePicks(bundle, it).compute(context) }.orEmpty()
        testCase["expectedEdgeResults"]?.let { assertSame("edge results", it, edgeResults) }

        val decision =
            subject.decide(
                SpecRequest(
                    bundleJson = SpecFixtures.text(bundleFile),
                    context = context,
                    defaults = testCase["defaults"]?.asObject() ?: sentinelDefaults(bundle, request),
                    edgeResults =
                        edgeResults.associate {
                            it["policyId"].asString() to Pair(it["allocationIndex"].asInt(), it["entityId"].asString())
                        },
                ),
            )
        check(testCase, decision)
    }

    /** Defaults no bundle contains, so a value that was never resolved cannot look correct. */
    private fun sentinelDefaults(
        bundle: JsonObject,
        request: JsonObject?,
    ): JsonObject {
        val keys = bundle["parameters"].asList().map { it.asObject()["key"].asString() }
        val requested = request?.get("parameters")?.asList()
        return keys.filter { requested == null || it in requested }.associateWith { "unresolved:$it" }
    }

    private fun check(
        testCase: JsonObject,
        decision: DecisionResult,
    ) {
        assertSame("assignments", testCase["expectedAssignments"].asObject(), decision.assignments)
        val layers = decision.metadata.layers.associateBy { it.layerId }
        testCase["expectedHashing"]?.asObject()?.forEach { (layerId, expected) ->
            checkHashing(layers.getValue(layerId), decision, expected.asObject())
        }
        testCase["expectedLayers"]?.asList()?.let { expected ->
            assertSame("layer order", expected.map { it.asObject()["layerId"] }, decision.metadata.layers.map { it.layerId })
            expected.forEach { checkLayer(layers.getValue(it.asObject()["layerId"].asString()), it.asObject()) }
        }
        val scoring = testCase["expectedScoring"]?.asObject()
        val allocation = testCase["expectedAllocation"]
        if (scoring != null || allocation != null) {
            val layer = decision.metadata.layers.single { it.probability != null }
            if (allocation != null) assertSame("allocation", allocation, layer.allocationName)
            if (scoring != null) checkScoring(layer, scoring)
        }
        testCase["expectedPolicies"]?.asObject()?.forEach { (policyId, value) ->
            val expected = value.asObject()
            val layer = decision.metadata.layers.single { it.policyId == policyId }
            assertSame("$policyId allocation name", expected["allocationName"], layer.allocationName)
            assertSame("$policyId allocation key", expected["allocationKey"], layer.allocationKey)
            checkScoring(layer, expected)
        }
    }

    private fun checkHashing(
        layer: LayerResolution,
        decision: DecisionResult,
        expected: JsonObject,
    ) {
        expected.requireKnownKeys("expectedHashing", "bucket", "comment", "unitKeyValue")
        assertSame("bucket of ${layer.layerId}", expected["bucket"].asInt(), layer.bucket)
        if ("unitKeyValue" in expected && layer.bucket >= 0) {
            val unitKeyValue = layer.unitKeyValue ?: decision.metadata.unitKeyValue
            assertSame("unit key value of ${layer.layerId}", expected["unitKeyValue"], unitKeyValue)
        }
    }

    private fun checkLayer(
        layer: LayerResolution,
        expected: JsonObject,
    ) {
        val id = layer.layerId
        expected.requireKnownKeys(
            "expectedLayers",
            "layerId",
            "bucket",
            "policyId",
            "allocationId",
            "allocationName",
            "unitKey",
            "unitKeyValue",
            "attributionOnly",
            "comment",
        )
        assertSame("bucket of $id", expected["bucket"].asInt(), layer.bucket)
        assertSame("policy of $id", expected["policyId"], layer.policyId)
        assertSame("allocation of $id", expected["allocationName"], layer.allocationName)
        assertSame("unit key of $id", expected["unitKey"], layer.unitKey)
        assertSame("unit key value of $id", expected["unitKeyValue"], layer.unitKeyValue)
        assertSame("attributionOnly of $id", expected["attributionOnly"] ?: false, layer.attributionOnly)
        if ("allocationId" in expected) assertSame("allocation ID of $id", expected["allocationId"], layer.allocationId)
    }

    private fun checkScoring(
        layer: LayerResolution,
        expected: JsonObject,
    ) {
        expected.requireKnownKeys(
            "scoring",
            "allocationName",
            "allocationKey",
            "scores",
            "probabilities",
            "selectedIndex",
            "seed",
            "comment",
        )
        // A decision shows neither the scores nor the seed, but the allocation depends on both.
        val probabilities = expected["probabilities"]?.asList() ?: return
        val index = expected["selectedIndex"]?.asInt() ?: return
        assertClose("probability of ${layer.layerId}", probabilities[index] as Double, layer.probability)
    }

    /** What the edge service would answer for the edge policies of a bundle. */
    private class EdgePicks(
        private val bundle: JsonObject,
        private val entityWeights: JsonObject,
    ) {
        fun compute(context: JsonObject): List<JsonObject> {
            val unitKeyValue = context[bundle["hashing"].asObject()["unitKey"]] as? String ?: return emptyList()
            return bundle["layers"]
                .asList()
                .flatMap { it.asObject()["policies"].asList() }
                .mapNotNull { pick(it.asObject(), context, unitKeyValue) }
        }

        private fun pick(
            policy: JsonObject,
            context: JsonObject,
            unitKeyValue: String,
        ): JsonObject? {
            val config = policy["entityConfig"]?.asObject() ?: return null
            if (config["resolutionMode"] != "edge" || policy["state"] != "running") return null
            val entityId = config["entityKeys"].asList().map { context[it.asString()] as? String ?: return null }.joinToString("_")
            val countKey = config["dynamicAllocations"]?.asObject()?.get("countKey")
            val count =
                if (countKey == null) {
                    policy["allocations"].asList().size
                } else {
                    (context[countKey] as? Double)?.toInt() ?: return null
                }
            val state = entityWeights[policy["id"]]?.asObject()
            val candidates = listOf(state?.get("entities")?.asObject()?.get(entityId), state?.get("_global"))
            val weights =
                candidates.filterNotNull().map { it.asObject()["weights"].asList() }.firstOrNull { it.size == count }
                    ?: List(count) { 1.0 / count }
            val index = AssignmentHash
                .weightedSelection(DoubleArray(count) { weights[it] as Double }, "$entityId:$unitKeyValue:${policy["id"]}")
            return mapOf("policyId" to policy["id"], "allocationIndex" to index.toDouble(), "entityId" to entityId)
        }
    }

    companion object {
        /** Fixtures that are not about resolution. A test class of its own covers each of them. */
        private val otherFixtures = setOf("entity_weights.json", "events_conformance.json", "exposure_shape.json", "hostile_bundles.json")

        private fun files(): List<String> = SpecFixtures.names.filter { it.startsWith("expected_") }

        /** Fixture files that no part of this harness reads. Must be empty. */
        fun unreadFixtures(): List<String> {
            val bundles = files().map { SpecFixtures.json(it)["bundle"] }
            return SpecFixtures.names - files().toSet() - bundles.map { it.asString() }.toSet() - otherFixtures
        }
    }
}
