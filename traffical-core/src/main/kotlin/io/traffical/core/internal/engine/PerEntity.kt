package io.traffical.core.internal.engine

import io.traffical.core.internal.bundle.EntityState
import io.traffical.core.internal.bundle.Policy
import io.traffical.core.internal.hash.AssignmentHash
import io.traffical.core.internal.number.Numbers

/** Per-entity policies: each entity (a product, a merchant) has its own allocation weights. */
internal object PerEntity {
    /** `null` if the context names no entity or gives no usable allocation count. */
    fun choose(
        policy: Policy,
        state: EntityState?,
        context: Map<String, Any?>,
        unitKeyValue: String,
    ): PerEntityChoice? {
        val config = policy.entityConfig ?: return null
        val entityId = entityId(config.entityKeys, context) ?: return null
        val count =
            if (config.dynamicCountKey != null) {
                Numbers.dynamicAllocationCount(context[config.dynamicCountKey]) ?: return null
            } else {
                policy.allocations.size
            }
        if (count == 0) return null
        val weights = weights(state, entityId, count)
        val index = AssignmentHash.weightedSelection(weights, "$entityId:$unitKeyValue:${policy.id}")
        return PerEntityChoice(entityId, WeightedChoice(index, weights[index]))
    }

    fun entityId(
        entityKeys: List<String>,
        context: Map<String, Any?>,
    ): String? {
        val parts = entityKeys.map { scalarString(context[it]) ?: return null }
        return parts.joinToString("_").takeIf { it.isNotEmpty() }
    }

    /** The entity's own weights, then the policy-wide ones, then uniform. */
    private fun weights(
        state: EntityState?,
        entityId: String,
        count: Int,
    ): DoubleArray =
        state?.entityWeights?.get(entityId)?.takeIf { it.size == count }
            ?: state?.globalWeights?.takeIf { it.size == count }
            ?: uniform(count)
}

internal class PerEntityChoice(
    val entityId: String,
    val choice: WeightedChoice,
)
