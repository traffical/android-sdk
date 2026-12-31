package io.traffical.core.internal.event

import io.traffical.core.DecisionResult
import io.traffical.core.InternalTrafficalApi
import io.traffical.core.LayerResolution

/** What every event of a client has in common. */
@InternalTrafficalApi
public class EventSource(
    public val orgId: String,
    public val projectId: String,
    public val env: String,
    public val sdkName: String,
    public val sdkVersion: String,
)

/** A policy and allocation that a tracked event is credited to. */
@InternalTrafficalApi
public class Attribution(
    public val layerId: String,
    public val policyId: String,
    public val policyKey: String?,
    public val allocationName: String,
    public val allocationKey: String?,
)

/** Builds event payloads as plain maps, in the shape of the `events` schema of the SDK spec. */
@InternalTrafficalApi
public class EventFactory(
    private val source: EventSource,
) {
    /**
     * The event ID is the decision ID, which is what exposures and tracked events refer to.
     *
     * Layers that the decision was not about are left out, as they are in exposures. Analysis skips
     * them, and with many layers they would be nearly all of the event.
     */
    public fun decision(
        decision: DecisionResult,
        latencyMs: Long? = null,
    ): Map<String, Any?> =
        base("decision", decision.decisionId, decision.metadata.unitKeyValue, decision.metadata.timestamp) {
            put("requestedParameters", decision.assignments.keys.toList())
            put("assignments", decision.assignments)
            put(
                "layers",
                decision.metadata.layers
                    .filterNot { it.attributionOnly }
                    .map(::layer),
            )
            putIfPresent("latencyMs", latencyMs)
            putIfPresent("context", decision.metadata.filteredContext)
            putIfPresent("configVersion", decision.metadata.configVersion)
        }

    /** [exposedLayers] must be what [Exposures.newlyExposed] returned, and not empty. */
    public fun exposure(
        id: String,
        timestamp: String,
        decision: DecisionResult,
        exposedLayers: List<LayerResolution>,
    ): Map<String, Any?> =
        base("exposure", id, decision.metadata.unitKeyValue, timestamp) {
            put("decisionId", decision.decisionId)
            put("assignments", decision.assignments)
            put("layers", exposedLayers.map(::layer))
            putIfPresent("context", decision.metadata.filteredContext)
            putIfPresent("configVersion", decision.metadata.configVersion)
        }

    public fun track(
        id: String,
        timestamp: String,
        unitKey: String,
        event: String,
        properties: Map<String, Any?>?,
        decisionId: String?,
        value: Double?,
        values: Map<String, Double>?,
        attribution: List<Attribution>,
        eventTimestamp: String?,
    ): Map<String, Any?> =
        base("track", id, unitKey, timestamp) {
            put("event", event)
            putIfPresent("decisionId", decisionId)
            putIfPresent("value", value)
            putIfPresent("values", values?.takeIf { it.isNotEmpty() })
            putIfPresent("properties", properties)
            putIfPresent("attribution", attribution.map(::attribution).takeIf { it.isNotEmpty() })
            putIfPresent("eventTimestamp", eventTimestamp)
        }

    private inline fun base(
        type: String,
        id: String,
        unitKey: String,
        timestamp: String,
        addFields: MutableMap<String, Any?>.() -> Unit,
    ): Map<String, Any?> {
        val event = LinkedHashMap<String, Any?>()
        event["type"] = type
        event["id"] = id
        event["orgId"] = source.orgId
        event["projectId"] = source.projectId
        event["env"] = source.env
        event["unitKey"] = unitKey
        event["timestamp"] = timestamp
        event.addFields()
        event["sdkName"] = source.sdkName
        event["sdkVersion"] = source.sdkVersion
        return event
    }

    private fun layer(layer: LayerResolution): Map<String, Any?> {
        val row = LinkedHashMap<String, Any?>()
        row["layerId"] = layer.layerId
        row["bucket"] = layer.bucket
        row.putIfPresent("policyId", layer.policyId)
        row.putIfPresent("policyKey", layer.policyKey)
        row.putIfPresent("allocationId", layer.allocationId)
        row.putIfPresent("allocationName", layer.allocationName)
        row.putIfPresent("allocationKey", layer.allocationKey)
        row.putIfPresent("unitKey", layer.unitKey)
        row.putIfPresent("unitKeyValue", layer.unitKeyValue)
        row.putIfPresent("probability", layer.probability)
        row.putIfPresent("modelVersion", layer.modelVersion)
        return row
    }

    private fun attribution(attribution: Attribution): Map<String, Any?> {
        val row = LinkedHashMap<String, Any?>()
        row["layerId"] = attribution.layerId
        row["policyId"] = attribution.policyId
        row.putIfPresent("policyKey", attribution.policyKey)
        row["allocationName"] = attribution.allocationName
        row.putIfPresent("allocationKey", attribution.allocationKey)
        return row
    }

    private fun MutableMap<String, Any?>.putIfPresent(
        key: String,
        value: Any?,
    ) {
        if (value != null) put(key, value)
    }
}
