package io.traffical.android.internal

import io.traffical.android.TrafficalState
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution

/**
 * What an extension of the client can take part in. Internal until its shape has proven itself.
 *
 * Hooks run in the order they were added, on the thread of the caller. They must be quick. One that
 * throws is reported and skipped.
 */
internal interface ClientHook {
    fun onInitialize() {}

    fun onConfigUpdate(state: TrafficalState) {}

    /** Can add to or change the context of a decision. Must return normalized values. */
    fun onBeforeDecision(context: Map<String, Any?>): Map<String, Any?> = context

    /** Not called for decisions that come from the cache. */
    fun onDecision(decision: DecisionResult) {}

    /** [layers] are those that were not exposed before in this session. */
    fun onExposure(
        decision: DecisionResult,
        layers: List<LayerResolution>,
    ) {}

    fun onTrack(
        event: String,
        properties: Map<String, Any?>?,
    ) {}

    fun onClose() {}
}

internal class HookDispatcher(
    private val hooks: List<ClientHook>,
    private val errors: ErrorReporter,
) {
    fun beforeDecision(context: Map<String, Any?>): Map<String, Any?> =
        hooks.fold(context) { current, hook -> errors.contain(TAG, fallback = { current }) { hook.onBeforeDecision(current) } }

    inline fun notify(call: (ClientHook) -> Unit) {
        for (hook in hooks) errors.contain(TAG) { call(hook) }
    }

    companion object {
        const val TAG = "hook"
    }
}
