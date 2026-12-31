package io.traffical.android.internal

import io.traffical.android.AttributionMode
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution
import io.traffical.core.internal.event.Attribution
import java.util.concurrent.atomic.AtomicInteger

/** Knows which policies a tracked event is credited to. */
internal class Attributions(
    private val mode: AttributionMode,
) {
    private val byUnit = BoundedCache<String, Credits>(MAX_UNITS)
    private val recentDecisions = BoundedCache<String, RecordedDecision>(MAX_DECISIONS)

    /** Goes up whenever something in [byUnit] changes. */
    private val version = AtomicInteger()

    /**
     * Must be called for every use of a decision, not only for the first one. A unit can change
     * back to an earlier allocation, for example in a policy that decides by context.
     */
    fun record(decision: DecisionResult) {
        val recorded = recentDecisions.get(decision.decisionId)
        // The usual case. This runs on every read of a parameter.
        if (recorded?.version == version.get()) return
        val own = if (mode == AttributionMode.DECISION) Credits().also { it.putAll(decision) }.toList() else emptyList()
        recentDecisions.put(decision.decisionId, RecordedDecision(decision.metadata.unitKeyValue, own, credit(decision)))
    }

    /** Returns the version of [byUnit] that has the decision in it. */
    private fun credit(decision: DecisionResult): Int {
        val unitKey = decision.metadata.unitKeyValue
        if (unitKey.isEmpty()) return version.get()
        return byUnit.withEntries { units ->
            val isNewUnit = unitKey !in units
            val hasChanged = units.getOrPut(unitKey, ::Credits).putAll(decision) || isNewUnit
            if (hasChanged) version.incrementAndGet() else version.get()
        }
    }

    /** The unit a recent decision was made for. */
    fun unitKeyOf(decisionId: String): String? =
        recentDecisions
            .get(decisionId)
            ?.unitKey
            ?.takeIf { it.isNotEmpty() }

    fun find(
        unitKey: String,
        decisionId: String?,
    ): List<Attribution> =
        when (mode) {
            AttributionMode.CUMULATIVE -> byUnit.withEntries { it[unitKey]?.toList() }.orEmpty()
            AttributionMode.DECISION ->
                decisionId?.let(recentDecisions::get)?.attributions.orEmpty()
        }

    /** The policies of one unit. If there are too many, those whose parameters the app has read win. */
    private class Credits {
        private val read = LinkedHashMap<String, Attribution>()
        private val others = LinkedHashMap<String, Attribution>()

        /** Returns whether that changed anything. */
        fun putAll(decision: DecisionResult): Boolean {
            var hasChanged = false
            for (layer in decision.metadata.layers) {
                if (put(attributionOf(layer) ?: continue, wasRead = !layer.attributionOnly)) hasChanged = true
            }
            return hasChanged
        }

        private fun put(
            attribution: Attribution,
            wasRead: Boolean,
        ): Boolean {
            val key = "${attribution.layerId}:${attribution.policyId}"
            if (wasRead) others.remove(key)
            val target = if (wasRead || key in read) read else others
            // So that it goes to the end.
            val previous = target.remove(key)
            target[key] = attribution
            if (target.size > MAX_PER_UNIT) target.remove(target.keys.first())
            return previous?.allocationName != attribution.allocationName
        }

        fun toList(): List<Attribution> = read.values + others.values.take(MAX_PER_UNIT - read.size)

        private fun attributionOf(layer: LayerResolution): Attribution? {
            return Attribution(
                layerId = layer.layerId,
                policyId = layer.policyId ?: return null,
                policyKey = layer.policyKey,
                allocationName = layer.allocationName ?: return null,
                allocationKey = layer.allocationKey,
            )
        }
    }

    /** Not the decision itself, because with many layers that is large. */
    private class RecordedDecision(
        val unitKey: String,
        /** Only for [AttributionMode.DECISION]. */
        val attributions: List<Attribution>,
        val version: Int,
    )

    private companion object {
        const val MAX_UNITS = 20
        const val MAX_PER_UNIT = 200
        const val MAX_DECISIONS = 300
    }
}
