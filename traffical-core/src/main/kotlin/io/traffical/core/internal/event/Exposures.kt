package io.traffical.core.internal.event

import io.traffical.core.DecisionResult
import io.traffical.core.InternalTrafficalApi
import io.traffical.core.LayerResolution

@InternalTrafficalApi
public object Exposures {
    /**
     * The layers a `trackExposure` call reports: those with an allocation, whose parameters the
     * decision asked for, and that [markIfNew] has not seen. No event is sent if none is left.
     *
     * A decision without a unit has none, because the backend refuses events without a unit.
     */
    public fun newlyExposed(
        decision: DecisionResult,
        markIfNew: (key: String) -> Boolean,
    ): List<LayerResolution> =
        decision.metadata.layers.filter { layer ->
            decision.metadata.unitKeyValue.isNotEmpty() &&
                !layer.attributionOnly &&
                layer.policyId != null &&
                layer.allocationName != null &&
                markIfNew(key(decision.metadata.unitKeyValue, layer))
        }

    /**
     * What counts as the same exposure: the unit, the layer, the policy and the allocation.
     *
     * A layer can bucket on something else than the unit, such as a store. Both are part of the key:
     * analysis counts units, so each user of a store has an exposure of their own.
     *
     * The policy is part of it because allocation names repeat: a new experiment in the same layer
     * usually has a "control" too, and its first exposure must not be dropped as a duplicate.
     */
    public fun key(
        unitKeyValue: String,
        layer: LayerResolution,
    ): String =
        listOf(
            unitKeyValue,
            layer.unitKeyValue.orEmpty(),
            layer.layerId,
            layer.policyId.orEmpty(),
            layer.allocationName.orEmpty(),
        ).joinToString("|") { "${it.length}:$it" }
}
