package io.traffical.core.internal.bundle

import io.traffical.core.InternalTrafficalApi
import io.traffical.core.internal.pattern.TextPattern

/** A validated config bundle. Instances only come out of [BundleParser] and never change. */
@InternalTrafficalApi
public class ConfigBundle internal constructor(
    public val version: String?,
    public val unitKey: String,
    public val bucketCount: Int,
    public val parameters: List<Parameter>,
    public val layers: List<Layer>,
    internal val entityState: Map<String, EntityState>,
    /** How long the server wants clients to wait before the next refresh, clamped. */
    public val suggestedRefreshMs: Long?,
) {
    /** Bundle parameters by key. One key can be declared in more than one layer. */
    internal val parametersByKey: Map<String, List<Parameter>> = parameters.groupBy { it.key }

    private val keysByLayer: Map<String, List<String>> = parameters.groupBy({ it.layerId }, { it.key })

    /** The layers that own the parameter [key]. Empty if the bundle does not have it. */
    public fun layerIdsOf(key: String): List<String> = parametersByKey[key].orEmpty().map { it.layerId }

    /** The keys of all parameters that [layerIds] own. */
    public fun parameterKeysOf(layerIds: List<String>): Set<String> = layerIds.flatMapTo(LinkedHashSet()) { keysByLayer[it].orEmpty() }

    /** What a developer should know about policies in this bundle that never match here, for the log. */
    public fun limitations(): List<String> {
        val policies = layers.flatMap { it.policies }.filter { it.isRunning }
        val edge = policies.filter { it.entityConfig?.isResolvedAtEdge == true }
        val patterns = policies.filter { policy -> policy.conditions.any { it.operator == "regex" && it.pattern == null } }
        return edge.map { "Policy ${it.id} never matches: it is resolved at the edge, which this SDK does not support." } +
            patterns.map { "Policy ${it.id} never matches: a pattern in its conditions is not valid, or would take too long to match." }
    }
}

@InternalTrafficalApi
public class Parameter internal constructor(
    public val key: String,
    public val layerId: String,
    /** The default, or [ABSENT] if the bundle carries a number that cannot be used. */
    public val defaultValue: Any?,
)

@InternalTrafficalApi
public class Layer internal constructor(
    public val id: String,
    /** Context field this layer buckets on instead of the project's unit key. Can be blank. */
    public val unitKey: String?,
    internal val policies: List<Policy>,
)

internal class Policy(
    val id: String,
    val key: String?,
    val isRunning: Boolean,
    val isAdaptive: Boolean,
    val allocations: List<Allocation>,
    val conditions: List<Condition>,
    val eligibleBuckets: Eligibility?,
    val loggedContextFields: List<String>,
    val contextualModel: ContextualModel?,
    val entityConfig: EntityConfig?,
)

internal class Allocation(
    val id: String?,
    val key: String?,
    val name: String,
    val buckets: BucketRange,
    val overrides: Map<String, Any?>,
)

/** Inclusive on both ends. */
internal class BucketRange(
    val start: Long,
    val end: Long,
) {
    operator fun contains(bucket: Int): Boolean = bucket in start..end

    /** Never overflows: both bounds are at most 2^53 − 1. */
    val size: Long get() = end - start + 1
}

/** The buckets that can take part in a policy at all. A bound that is `null` does not limit. */
internal class Eligibility(
    val start: Double?,
    val end: Double?,
) {
    operator fun contains(bucket: Int): Boolean = (start == null || bucket >= start) && (end == null || bucket <= end)
}

internal class Condition(
    val field: String,
    val operator: String,
    /** The operand, or [ABSENT] if the bundle has none. */
    val value: Any?,
    /** The operand list, or `null` if the bundle has none or it is not an array. */
    val values: List<Any?>?,
) {
    /** Compiled once, when the bundle is parsed. `null` if there is none that can be used. */
    val pattern: TextPattern? = if (operator == "regex" && value is String) TextPattern.compile(value) else null
}

internal class ContextualModel(
    val gamma: Double,
    val probabilityFloor: Double,
    val defaultScore: Double,
    val coefficients: Map<String, Coefficients>,
    val version: String?,
)

internal class Coefficients(
    val intercept: Double,
    val numeric: List<NumericCoefficient>,
    val categorical: List<CategoricalCoefficient>,
)

internal class NumericCoefficient(
    val key: String,
    val coefficient: Double,
    val missing: Double,
)

internal class CategoricalCoefficient(
    val key: String,
    val values: Map<String, Double>,
    val missing: Double,
)

internal class EntityConfig(
    val entityKeys: List<String>,
    /** `true` if the policy needs a result from the edge, which this SDK does not fetch. */
    val isResolvedAtEdge: Boolean,
    val dynamicCountKey: String?,
)

internal class EntityState(
    val globalWeights: DoubleArray?,
    val entityWeights: Map<String, DoubleArray>,
)

/** Stands for "there is no value here", which the bundle format tells apart from `null`. */
internal val ABSENT: Any = object {
    override fun toString(): String = "ABSENT"
}
