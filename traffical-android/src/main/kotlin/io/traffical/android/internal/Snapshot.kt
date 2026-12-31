package io.traffical.android.internal

import io.traffical.android.ConfigSource
import io.traffical.android.ParameterError
import io.traffical.core.DecisionMetadata
import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution
import io.traffical.core.internal.bundle.ConfigBundle
import io.traffical.core.internal.engine.Evaluation
import io.traffical.core.internal.engine.scalarString
import io.traffical.core.internal.event.EventIds
import java.util.Collections

/** Who the current user is. Both are `null` until the stored identity has been read. */
internal class Identity(
    /** The anonymous ID of this installation. Never overwritten. */
    val stableId: String? = null,
    /** Set by `identify`. */
    val userId: String? = null,
    /** The app has called `identify` or `reset`, so the stored user is out of date. */
    val isSetByApp: Boolean = false,
) {
    val unitKey: String? get() = userId ?: stableId

    /** Adds what was read from disk. */
    fun completedBy(stored: Identity) = Identity(stored.stableId, if (isSetByApp) userId else stored.userId, isSetByApp)
}

internal class ActiveConfig(
    val bundle: ConfigBundle,
    val source: ConfigSource,
) {
    /** At least one. */
    val layerCount: Int = maxOf(bundle.layers.size, 1)
}

/** What decisions need besides the snapshot itself. */
internal class DecisionTools(
    val ids: EventIds,
    val clock: Clock,
)

/** A decision, and whether this call made it or found it in the cache. */
internal class Decision(
    val result: DecisionResult,
    val isNew: Boolean,
)

/** One parameter, as the typed getters need it. */
internal class ParameterRead(
    /** `null` if there is no value. */
    val value: Any?,
    val reason: DecisionReason,
    val error: ParameterError? = null,
    val layer: LayerResolution? = null,
    val decision: Decision? = null,
)

/**
 * Everything a decision depends on, at one moment. A change makes a new snapshot, so a read never
 * sees half of one.
 *
 * Each snapshot remembers its decisions. Reading the same thing twice returns the same decision
 * with the same ID, and that is what keeps a screen that redraws 60 times a second from producing
 * 60 decision events a second. A context that changes all the time makes no difference to that, as
 * long as the decisions come out the same.
 */
internal class Snapshot private constructor(
    private val tools: DecisionTools,
    val config: ActiveConfig?,
    val identity: Identity,
    val deviceInfo: Map<String, Any?>,
    val context: Map<String, Any?>,
    /** What was in the [context] when the user was set. A unit among it is the user before. */
    private val keysBeforeUser: Set<String>,
    val overrides: Map<String, Any?>,
    /** All snapshots with the same config share it. */
    private val reported: BoundedCache<Outcome, ReportedDecision>,
) {
    /** What the client starts with: nothing. */
    constructor(tools: DecisionTools) :
        this(tools, null, Identity(), emptyMap(), emptyMap(), emptySet(), emptyMap(), BoundedCache(1))

    private val layerCount = config?.layerCount ?: 1
    private val evaluations =
        BoundedCache<Map<String, Any?>, CachedEvaluation>((MAX_EVALUATED_LAYERS / layerCount).coerceIn(MIN_EVALUATIONS, MAX_EVALUATIONS))
    private val projectUnitKey: String get() = config?.bundle?.unitKey ?: DEFAULT_UNIT_KEY

    fun with(
        config: ActiveConfig? = this.config,
        identity: Identity = this.identity,
        deviceInfo: Map<String, Any?> = this.deviceInfo,
        overrides: Map<String, Any?> = this.overrides,
    ): Snapshot = with(config, identity, deviceInfo, context, keysBeforeUser, overrides)

    /** Replaces the context. */
    fun withContext(context: Map<String, Any?>): Snapshot =
        if (context == this.context && context.keys.none { it in keysBeforeUser }) {
            this
        } else {
            with(context = context, keysBeforeUser = emptySet())
        }

    fun withContextChanges(changes: Map<String, Any?>): Snapshot {
        val context = context + changes
        return if (context == this.context && changes.keys.none { it in keysBeforeUser }) {
            this
        } else {
            with(context = context, keysBeforeUser = keysBeforeUser - changes.keys)
        }
    }

    /** All facts in the context stay, apart from one that names the unit. Which one that is may only turn out later, with the config. */
    fun withUser(userId: String?): Snapshot =
        with(identity = Identity(identity.stableId, userId, isSetByApp = true), keysBeforeUser = context.keys)

    private fun with(
        config: ActiveConfig? = this.config,
        identity: Identity = this.identity,
        deviceInfo: Map<String, Any?> = this.deviceInfo,
        context: Map<String, Any?> = this.context,
        keysBeforeUser: Set<String> = this.keysBeforeUser,
        overrides: Map<String, Any?> = this.overrides,
    ): Snapshot {
        val reported =
            if (config === this.config) reported else BoundedCache(maxOf(MIN_REPORTED, 2 * (config?.layerCount ?: 1)))
        return Snapshot(tools, config, identity, deviceInfo, context, keysBeforeUser, overrides, reported)
    }

    /** The unit that something without a context of its own belongs to, or `null` before start. */
    val unitKey: String?
        get() =
            context[projectUnitKey]
                .takeIf { projectUnitKey !in keysBeforeUser }
                ?.let(::scalarString)
                ?.takeIf { it.isNotEmpty() }
                ?: identity.unitKey

    /** Any fact in the context can be the unit, and only the config tells which one is. */
    val isUnitKeyUncertain: Boolean get() = config == null && context.keys.any { it !in keysBeforeUser }

    /** Resolves the parameters in [defaults]. Both arguments must be normalized. */
    fun decide(
        callContext: Map<String, Any?>,
        defaults: Map<String, Any?>,
    ): Decision {
        val bundle = config?.bundle ?: return Decision(unresolved(defaults, DecisionReason.NO_BUNDLE).withOverrides(), isNew = false)
        return decide(bundle, callContext, defaults) { defaults }
    }

    /**
     * Resolves a single parameter.
     *
     * It is decided together with all parameters of the layer that owns it. That gives one decision
     * per layer, however many of its parameters are read and in whatever order. It is not decided
     * together with the whole config: such a decision would claim that the unit takes part in every
     * experiment, and analysis would count it there.
     */
    fun read(
        key: String,
        callContext: Map<String, Any?>,
    ): ParameterRead {
        val override = overrides[key]
        val bundle = config?.bundle ?: return ParameterRead(override, DecisionReason.NO_BUNDLE)
        val layerIds = bundle.layerIdsOf(key)
        if (layerIds.isEmpty()) return ParameterRead(override, DecisionReason.DEFAULT, ParameterError.NOT_FOUND)
        val decision =
            decide(bundle, callContext, layerIds) {
                bundle.parameterKeysOf(layerIds).associateWith { null }
            }
        val layer = decision.result.metadata.layers
            .lastOrNull { it.layerId in layerIds }
        return ParameterRead(
            value = decision.result.assignments[key],
            reason = if (layer?.policyId != null) DecisionReason.RESOLVED else DecisionReason.DEFAULT,
            layer = layer,
            decision = decision,
        )
    }

    /** @param request a map of defaults, or the list of layers that a typed getter reads from */
    private inline fun decide(
        bundle: ConfigBundle,
        callContext: Map<String, Any?>,
        request: Any,
        defaults: () -> Map<String, Any?>,
    ): Decision {
        val now = tools.clock.elapsedMs()
        val cached =
            evaluations.get(callContext)
                ?: CachedEvaluation(evaluate(bundle, callContext), maxOf(MIN_DECISIONS, 2 * layerCount)).also {
                    evaluations
                        .put(callContext, it)
                }
        cached.decisions
            .get(request)
            ?.takeIf { isCurrent(it.madeAt, now) }
            ?.let { return Decision(it.result, isNew = false) }

        val values = defaults()
        val evaluation = cached.evaluation
        val own = ReportedDecision(tools.ids.decision(), tools.clock.isoNow(), now)
        val result = evaluation.decide(own.decisionId, own.timestamp, values).withOverrides()
        val outcome =
            Outcome(request, evaluation.unitKeyValue, result.assignments, evaluation.allocationsHash, evaluation.observation(result))
        // Two threads can get here at once. Only one of them may report the decision.
        val first =
            reported.withEntries { entries ->
                entries[outcome]?.takeIf { isCurrent(it.madeAt, now) } ?: own.also { entries[outcome] = it }
            }
        val isNew = first === own
        val current = if (isNew) result else evaluation.decide(first.decisionId, first.timestamp, values).withOverrides()
        cached.decisions.put(request, CachedDecision(current, first.madeAt))
        return Decision(current, isNew)
    }

    private fun evaluate(
        bundle: ConfigBundle,
        callContext: Map<String, Any?>,
    ): Evaluation {
        val merged = LinkedHashMap(deviceInfo)
        // The device is not the user, whatever a provider of the app calls its fields.
        merged.remove(bundle.unitKey)
        merged.putAll(context)
        if (bundle.unitKey in keysBeforeUser) merged.remove(bundle.unitKey)
        merged.putAll(callContext)
        if (scalarString(merged[bundle.unitKey]).isNullOrEmpty() && identity.unitKey != null) merged[bundle.unitKey] = identity.unitKey
        return Evaluation.evaluate(bundle, merged)
    }

    /** A decision that has nothing but the caller's [defaults]. */
    fun unresolved(
        defaults: Map<String, Any?>,
        reason: DecisionReason,
    ): DecisionResult =
        DecisionResult(
            decisionId = tools.ids.decision(),
            assignments = defaults,
            metadata =
                DecisionMetadata(
                    timestamp = tools.clock.isoNow(),
                    unitKeyValue = "",
                    layers = emptyList(),
                    filteredContext = null,
                    configVersion = config?.bundle?.version,
                    reason = reason,
                ),
        )

    private fun DecisionResult.withOverrides(): DecisionResult {
        val applied = overrides.filterKeys { it in assignments }
        return if (applied.isEmpty()) this else DecisionResult(decisionId, Collections.unmodifiableMap(assignments + applied), metadata)
    }

    /**
     * What makes a decision worth reporting: who got which allocation and which values. With one of
     * them alone, a control group whose values are the defaults would go unnoticed.
     *
     * In a policy that decides by context, a decision in another context is another decision, even
     * with the same allocation. It had another probability, and that is what the policy learns from.
     */
    private data class Outcome(
        val request: Any,
        val unitKey: String,
        val assignments: Map<String, Any?>,
        val allocationsHash: Long,
        val observation: List<Any?>,
    )

    /** What is left of a decision in memory: enough to give the next one with the same outcome the same ID. */
    private class ReportedDecision(
        val decisionId: String,
        val timestamp: String,
        val madeAt: Long,
    )

    private class CachedEvaluation(
        val evaluation: Evaluation,
        maxDecisions: Int,
    ) {
        /** By request. */
        val decisions = BoundedCache<Any, CachedDecision>(maxDecisions)
    }

    private class CachedDecision(
        val result: DecisionResult,
        val madeAt: Long,
    )

    private companion object {
        /** The unit key of most projects. Only used until a config says otherwise. */
        const val DEFAULT_UNIT_KEY = "userId"

        /** A list whose rows each pass their own context should still hit the cache. */
        const val MAX_EVALUATIONS = 256
        const val MIN_EVALUATIONS = 8

        /** Limits the memory that evaluations take, because each of them has a row for every layer. */
        const val MAX_EVALUATED_LAYERS = 20_000
        const val MIN_DECISIONS = 64

        /**
         * There have to be more of these than layers. Otherwise a screen that reads all parameters
         * would report all decisions again whenever it is drawn.
         */
        const val MIN_REPORTED = 2_000

        /** Decisions are made again after an hour, so that a user who returns is counted again. */
        const val DECISION_TTL_MS = 3_600_000L

        fun isCurrent(
            madeAt: Long,
            now: Long,
        ): Boolean = now - madeAt < DECISION_TTL_MS
    }
}
