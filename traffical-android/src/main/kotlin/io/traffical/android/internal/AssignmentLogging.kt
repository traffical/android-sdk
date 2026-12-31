package io.traffical.android.internal

import io.traffical.android.AssignmentLogEntry
import io.traffical.android.AssignmentLogger
import io.traffical.android.AssignmentType
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution
import io.traffical.core.internal.event.EventIds
import io.traffical.core.internal.event.EventSource
import io.traffical.core.internal.event.Exposures

/** Feeds the app's [AssignmentLogger]. */
internal class AssignmentLogging(
    private val logger: AssignmentLogger,
    private val source: EventSource,
    private val ids: EventIds,
    private val clock: Clock,
    private val anonymousId: () -> String?,
    isDeduplicated: Boolean,
    private val runCallback: (() -> Unit) -> Unit,
) : ClientHook {
    private val logged = if (isDeduplicated) BoundedCache<String, Unit>(MAX_LOGGED) else null
    private val isLogging = ThreadLocal<Boolean>()

    override fun onDecision(decision: DecisionResult) = log(decision, decision.metadata.layers, AssignmentType.DECISION)

    override fun onExposure(
        decision: DecisionResult,
        layers: List<LayerResolution>,
    ) = log(decision, layers, AssignmentType.EXPOSURE)

    private fun log(
        decision: DecisionResult,
        layers: List<LayerResolution>,
        type: AssignmentType,
    ) {
        // A logger that reads a parameter causes a decision of its own. Logging that one as well
        // would never end.
        if (isLogging.get() == true) return
        val entries = layers.mapNotNull { entry(decision, it, type) }
        if (entries.isEmpty()) return
        runCallback {
            isLogging.set(true)
            try {
                entries.forEach(logger::log)
            } finally {
                isLogging.remove()
            }
        }
    }

    private fun entry(
        decision: DecisionResult,
        layer: LayerResolution,
        type: AssignmentType,
    ): AssignmentLogEntry? {
        val unitKey = decision.metadata.unitKeyValue
        val policyId = layer.policyId ?: return null
        val allocationName = layer.allocationName ?: return null
        if (unitKey.isEmpty() && layer.unitKeyValue.isNullOrEmpty()) return null
        if (logged?.put("${type.wireName}|${Exposures.key(unitKey, layer)}", Unit) != null) return null
        return AssignmentLogEntry(
            id = ids.assignment(),
            type = type,
            timestamp =
                when (type) {
                    AssignmentType.DECISION -> decision.metadata.timestamp
                    AssignmentType.EXPOSURE -> clock.isoNow()
                },
            unitKey = unitKey,
            layerId = layer.layerId,
            policyId = policyId,
            policyKey = layer.policyKey,
            allocationId = layer.allocationId,
            allocationName = allocationName,
            allocationKey = layer.allocationKey,
            bucket = layer.bucket,
            probability = layer.probability,
            modelVersion = layer.modelVersion,
            layerUnitKey = layer.unitKey,
            layerUnitKeyValue = layer.unitKeyValue,
            decisionId = decision.decisionId,
            anonymousId = anonymousId(),
            configVersion = decision.metadata.configVersion,
            properties = decision.metadata.filteredContext,
            orgId = source.orgId,
            projectId = source.projectId,
            env = source.env,
            sdkName = source.sdkName,
            sdkVersion = source.sdkVersion,
        )
    }

    private companion object {
        const val MAX_LOGGED = 1_000
    }
}
