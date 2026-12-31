package io.traffical.spec

import io.traffical.core.DecisionMetadata
import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution

/** The event schema, with the conformance and exposure-shape fixtures that go with it. */
object EventSpec {
    private val schema by lazy { SchemaValidator(SpecFixtures.json("events.schema.json")) }

    /** Fails if [event] is not a valid event payload. */
    fun assertValid(event: JsonObject) {
        val errors = schema.validate(event)
        if (errors.isNotEmpty()) throw AssertionError("invalid ${event["type"]} event: $errors")
    }

    /** `events_conformance.json`. Checks the validator itself, so [assertValid] can be trusted. */
    fun schemaCases(): List<SpecCase> =
        cases("events_conformance.json") { case ->
            case.requireKnownKeys("event case", "name", "comment", "event", "valid")
            assertSame("valid", case["valid"], schema.validate(case["event"].asObject()).isEmpty())
        }

    /**
     * `exposure_shape.json`. [trackExposure] gets a decision and the exposures that already
     * happened, and returns the events that one `trackExposure` call sends.
     */
    fun exposureCases(
        trackExposure: (decision: DecisionResult, alreadyExposed: List<LayerResolution>) -> List<JsonObject>,
    ): List<SpecCase> =
        cases("exposure_shape.json") { case ->
            case.requireKnownKeys(
                "exposure case",
                "name",
                "comment",
                "unitKey",
                "configVersion",
                "assignments",
                "resolvedLayers",
                "alreadyExposed",
                "expectedEvents",
            )
            val layers = case["resolvedLayers"].asList().map { layer(it.asObject()) }
            val alreadyExposed =
                case["alreadyExposed"].asList().map { it.asObject() }.map { seen ->
                    assertSame("unit of an earlier exposure", case["unitKey"], seen["unitKey"] ?: case["unitKey"])
                    layers.single { it.layerId == seen["layerId"] && it.allocationName == seen["allocationName"] }
                }
            val decision =
                DecisionResult(
                    decisionId = "dec_01JZ0000000000000000000000",
                    assignments = case["assignments"].asObject(),
                    metadata =
                        DecisionMetadata(
                            timestamp = "2026-01-01T00:00:00.000Z",
                            unitKeyValue = case["unitKey"].asString(),
                            layers = layers,
                            filteredContext = null,
                            configVersion = case["configVersion"].asString(),
                            reason = DecisionReason.RESOLVED,
                        ),
                )
            val events = trackExposure(decision, alreadyExposed)
            val expected = case["expectedEvents"].asList().map { it.asObject() }
            assertSame("number of events", expected.size, events.size)
            expected.zip(events).forEach { (expectedEvent, event) ->
                assertValid(event)
                checkEvent(expectedEvent, event)
            }
        }

    private fun checkEvent(
        expected: JsonObject,
        actual: JsonObject,
    ) {
        for ((key, value) in expected) {
            when (key) {
                // The spec leaves open whether assignments are narrowed to the exposed layers.
                // Every SDK sends the full set, so the narrowed one must be contained in it.
                "assignments" -> value.asObject().forEach { (name, item) -> assertSame(name, item, actual[key].asObject()[name]) }
                // Differ per SDK and per run. The schema check covers their format.
                "timestamp", "sdkName", "sdkVersion" -> Unit
                else -> assertSame(key, value, actual[key])
            }
        }
    }

    private fun layer(row: JsonObject): LayerResolution {
        row.requireKnownKeys(
            "resolved layer",
            "layerId",
            "bucket",
            "policyId",
            "policyKey",
            "allocationId",
            "allocationName",
            "allocationKey",
            "unitKey",
            "unitKeyValue",
            "probability",
            "modelVersion",
            "attributionOnly",
        )
        return LayerResolution(
            layerId = row["layerId"].asString(),
            bucket = row["bucket"].asInt(),
            policyId = row["policyId"] as String?,
            policyKey = row["policyKey"] as String?,
            allocationId = row["allocationId"] as String?,
            allocationName = row["allocationName"] as String?,
            allocationKey = row["allocationKey"] as String?,
            unitKey = row["unitKey"] as String?,
            unitKeyValue = row["unitKeyValue"] as String?,
            probability = row["probability"] as Double?,
            modelVersion = row["modelVersion"] as String?,
            attributionOnly = row["attributionOnly"] == true,
        )
    }

    private fun cases(
        file: String,
        run: (JsonObject) -> Unit,
    ): List<SpecCase> {
        val cases = SpecFixtures.json(file)["testCases"].asList().map { it.asObject() }
        if (cases.isEmpty()) throw AssertionError("$file has no test cases")
        return cases.map { SpecCase(file, it["name"].asString()) { run(it) } }
    }
}
