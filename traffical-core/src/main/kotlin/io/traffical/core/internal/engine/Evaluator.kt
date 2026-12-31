package io.traffical.core.internal.engine

import io.traffical.core.DecisionMetadata
import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.InternalTrafficalApi
import io.traffical.core.LayerResolution
import io.traffical.core.internal.bundle.ABSENT
import io.traffical.core.internal.bundle.Allocation
import io.traffical.core.internal.bundle.ConfigBundle
import io.traffical.core.internal.bundle.Layer
import io.traffical.core.internal.bundle.Policy
import io.traffical.core.internal.hash.AssignmentHash
import io.traffical.core.internal.number.Numbers
import io.traffical.core.internal.number.ecmaScriptString
import java.util.Collections

/**
 * The allocation the edge service picked for a policy.
 *
 * No client asks the edge service yet. The engine supports it because the specification has it.
 */
@InternalTrafficalApi
public class EdgeResult(
    public val allocationIndex: Int,
    public val entityId: String,
)

/**
 * One bundle evaluated against one context.
 *
 * Which policy and allocation a unit gets does not depend on the parameters a caller asks for, so
 * that part runs once, here. [decide] then only picks values, which makes repeated reads cheap.
 */
@InternalTrafficalApi
public class Evaluation private constructor(
    private val bundle: ConfigBundle,
    /** The project-level unit value, or an empty string if the context has none. */
    public val unitKeyValue: String,
    private val outcomes: List<LayerOutcome>,
    private val filteredContext: Map<String, Any?>?,
) {
    /**
     * Resolves the parameters named by [defaults], which must be normalized.
     *
     * A policy override wins over the bundle default, which wins over the caller's default.
     */
    public fun decide(
        decisionId: String,
        timestamp: String,
        defaults: Map<String, Any?>,
    ): DecisionResult {
        val values = LinkedHashMap(defaults)
        val requestedLayers = HashSet<String>()
        for (key in defaults.keys) {
            for (parameter in bundle.parametersByKey[key].orEmpty()) {
                if (parameter.defaultValue !== ABSENT) values[key] = parameter.defaultValue
                requestedLayers.add(parameter.layerId)
            }
        }
        val requested = HashMap<Int, LayerResolution>()
        for ((index, outcome) in outcomes.withIndex()) {
            if (outcome.layer.id !in requestedLayers) continue
            outcome.applyOverrides(values)
            requested[index] = outcome.toResolution(attributionOnly = false)
        }
        return DecisionResult(
            decisionId = decisionId,
            assignments = Collections.unmodifiableMap(values),
            metadata =
                DecisionMetadata(
                    timestamp = timestamp,
                    unitKeyValue = unitKeyValue,
                    layers = LayerRows(outcomes, requested),
                    filteredContext = filteredContext,
                    configVersion = bundle.version,
                    reason = if (outcomes.any { it.policy != null }) DecisionReason.RESOLVED else DecisionReason.DEFAULT,
                ),
        )
    }

    /** Tells apart who got which allocation, in all layers. */
    public val allocationsHash: Long by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val input = StringBuilder()
        for (outcome in outcomes) {
            val layer = outcome.unrequested
            for (value in listOf(layer.policyId, layer.allocationName, layer.unitKeyValue, layer.entityId)) {
                if (value == null) input.append('-') else input.append(value.length).append(':').append(value)
            }
        }
        AssignmentHash.hash64(input.toString())
    }

    /**
     * What the policies that [decision] is about can learn from, next to the allocation: how likely
     * it was, and the context that they log. Empty if none of them has probabilities. [decision]
     * must come from [decide].
     */
    public fun observation(decision: DecisionResult): List<Any?> =
        outcomes
            .filterIndexed { index, outcome -> outcome.allocation?.probability != null && !decision.metadata.layers[index].attributionOnly }
            .flatMap { outcome ->
                val logged = outcome.policy?.loggedContextFields.orEmpty()
                listOf(outcome.allocation?.probability, outcome.allocation?.modelVersion, logged.associateWith { filteredContext?.get(it) })
            }

    public companion object {
        /** Evaluates every layer of [bundle]. [context] must be normalized. */
        public fun evaluate(
            bundle: ConfigBundle,
            context: Map<String, Any?>,
            edgeResults: Map<String, EdgeResult> = emptyMap(),
        ): Evaluation {
            val unitKeyValue = scalarString(context[bundle.unitKey]).orEmpty()
            val resolver = LayerResolver(bundle, context, edgeResults)
            val outcomes = bundle.layers.map { resolver.resolve(it, unitKeyValue) }
            return Evaluation(bundle, unitKeyValue, outcomes, loggedContext(outcomes, context))
        }

        /** The context fields that the matched policies are allowed to write to events. */
        private fun loggedContext(
            outcomes: List<LayerOutcome>,
            context: Map<String, Any?>,
        ): Map<String, Any?>? {
            val result = LinkedHashMap<String, Any?>()
            for (outcome in outcomes) {
                for (field in outcome.policy?.loggedContextFields.orEmpty()) {
                    val value = Conditions.lookUp(field, context)
                    if (value !== ABSENT) result[field] = value
                }
            }
            return if (result.isEmpty()) null else Collections.unmodifiableMap(result)
        }
    }
}

/** The rows of one decision. With many layers, a list of its own for each decision would take a lot of memory. */
private class LayerRows(
    private val outcomes: List<LayerOutcome>,
    /** By index. */
    private val requested: Map<Int, LayerResolution>,
) : AbstractList<LayerResolution>(),
    RandomAccess {
    override val size: Int get() = outcomes.size

    override fun get(index: Int): LayerResolution = requested[index] ?: outcomes[index].unrequested
}

/** What one layer resolved to, before anyone asked for a parameter. */
internal class LayerOutcome(
    val layer: Layer,
    val bucket: Int,
    val unitKeyValue: String? = null,
    val policy: Policy? = null,
    val allocation: ChosenAllocation? = null,
    /** `false` for a blank unit-key override, which is reported without its unit key. */
    val reportsUnitKey: Boolean = true,
) {
    /** Shared by all decisions that did not ask for this layer. */
    val unrequested: LayerResolution by lazy(LazyThreadSafetyMode.PUBLICATION) { toResolution(attributionOnly = true) }

    fun applyOverrides(values: MutableMap<String, Any?>) {
        for ((key, value) in allocation?.overrides.orEmpty()) {
            if (values.containsKey(key)) values[key] = value
        }
    }

    fun toResolution(attributionOnly: Boolean): LayerResolution {
        val overridesUnitKey = layer.unitKey != null && reportsUnitKey
        return LayerResolution(
            layerId = layer.id,
            bucket = bucket,
            policyId = policy?.id,
            policyKey = policy?.key,
            allocationId = allocation?.id,
            allocationName = allocation?.name,
            allocationKey = allocation?.key,
            unitKey = if (overridesUnitKey) layer.unitKey else null,
            unitKeyValue = if (overridesUnitKey) unitKeyValue.orEmpty() else null,
            probability = allocation?.probability,
            modelVersion = allocation?.modelVersion,
            attributionOnly = attributionOnly,
            entityId = allocation?.entityId,
        )
    }

    companion object {
        const val NO_BUCKET = -1
    }
}

internal class ChosenAllocation(
    val id: String?,
    val name: String,
    val key: String?,
    val overrides: Map<String, Any?>,
    probability: Double? = null,
    val modelVersion: String? = null,
    val entityId: String? = null,
) {
    /** Only a value in (0, 1] is a usable propensity. Anything else is left out, not clamped. */
    val probability: Double? = probability?.takeIf { it > 0.0 && it <= 1.0 }

    constructor(
        allocation: Allocation,
        probability: Double? = null,
        modelVersion: String? = null,
        entityId: String? = null,
    ) : this(allocation.id, allocation.name, allocation.key, allocation.overrides, probability, modelVersion, entityId)
}

private class LayerResolver(
    private val bundle: ConfigBundle,
    private val context: Map<String, Any?>,
    private val edgeResults: Map<String, EdgeResult>,
) {
    fun resolve(
        layer: Layer,
        projectUnitKeyValue: String,
    ): LayerOutcome {
        // A blank override is a configuration mistake. The layer is skipped: falling back to the
        // project's unit key would bucket on the wrong entity.
        if (layer.unitKey != null && layer.unitKey.isBlank()) {
            return LayerOutcome(layer, LayerOutcome.NO_BUCKET, reportsUnitKey = false)
        }
        val unitKeyValue = if (layer.unitKey == null) projectUnitKeyValue else scalarString(context[layer.unitKey]).orEmpty()
        if (unitKeyValue.isEmpty()) return LayerOutcome(layer, LayerOutcome.NO_BUCKET)

        val bucket = AssignmentHash.bucket(unitKeyValue, layer.id, bundle.bucketCount)
        for (policy in layer.policies) {
            if (!policy.isRunning) continue
            if (policy.eligibleBuckets != null && bucket !in policy.eligibleBuckets) continue
            if (!Conditions.matchesAll(policy.conditions, context)) continue
            val edgeResult = if (policy.entityConfig?.isResolvedAtEdge == true) edgeResults[policy.id] else null
            val allocation = choose(policy, bucket, unitKeyValue, edgeResult)
            // An edge result that points to no allocation comes from another version of the config.
            // The policy still counts as matched, so that the unit does not end up in the next one.
            if (allocation == null && edgeResult == null) continue
            return LayerOutcome(layer, bucket, unitKeyValue, policy, allocation)
        }
        return LayerOutcome(layer, bucket, unitKeyValue)
    }

    private fun choose(
        policy: Policy,
        bucket: Int,
        unitKeyValue: String,
        edgeResult: EdgeResult?,
    ): ChosenAllocation? {
        val contextual = Contextual.choose(policy, context, unitKeyValue)
        if (contextual != null) {
            return ChosenAllocation(
                policy.allocations[contextual.index],
                probability = contextual.probability,
                modelVersion = policy.contextualModel?.version,
            )
        }
        val entityConfig = policy.entityConfig ?: return chooseByBucket(policy, bucket)
        return if (entityConfig.isResolvedAtEdge) {
            edgeResult?.let {
                chooseByEdgeResult(policy, it)
            }
        } else {
            chooseByEntity(policy, unitKeyValue)
        }
    }

    private fun chooseByBucket(
        policy: Policy,
        bucket: Int,
    ): ChosenAllocation? {
        val allocation = policy.allocations.firstOrNull { bucket in it.buckets } ?: return null
        val probability = if (policy.isAdaptive) allocation.buckets.size.toDouble() / bundle.bucketCount else null
        return ChosenAllocation(allocation, probability)
    }

    private fun chooseByEntity(
        policy: Policy,
        unitKeyValue: String,
    ): ChosenAllocation? {
        val result = PerEntity.choose(policy, bundle.entityState[policy.id], context, unitKeyValue) ?: return null
        val probability = result.choice.probability
        if (policy.entityConfig?.dynamicCountKey != null) {
            return dynamicAllocation(policy, result.choice.index, probability, result.entityId)
        }
        return ChosenAllocation(policy.allocations[result.choice.index], probability, entityId = result.entityId)
    }

    private fun chooseByEdgeResult(
        policy: Policy,
        result: EdgeResult,
    ): ChosenAllocation? {
        if (policy.entityConfig?.dynamicCountKey != null) {
            if (result.allocationIndex !in 0 until Numbers.MAX_DYNAMIC_ALLOCATIONS) return null
            return dynamicAllocation(policy, result.allocationIndex, null, result.entityId)
        }
        val allocation = policy.allocations.getOrNull(result.allocationIndex) ?: return null
        return ChosenAllocation(allocation, entityId = result.entityId)
    }

    /** Dynamic allocations are positions in a list the app owns, so they carry no overrides. */
    private fun dynamicAllocation(
        policy: Policy,
        index: Int,
        probability: Double?,
        entityId: String,
    ): ChosenAllocation =
        ChosenAllocation(
            id = "${policy.id}_dynamic_$index",
            name = index.toString(),
            key = null,
            overrides = emptyMap(),
            probability = probability,
            entityId = entityId,
        )
}

/** The canonical string form of a scalar, or `null` for anything that has none. */
@InternalTrafficalApi
public fun scalarString(value: Any?): String? =
    when (value) {
        is String -> value
        is Double -> ecmaScriptString(value)
        is Boolean -> value.toString()
        else -> null
    }
