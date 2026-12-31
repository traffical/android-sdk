package io.traffical.android

import io.traffical.core.InternalTrafficalApi

/** Receives errors that the SDK contained. Runs on a background thread. */
public fun interface ErrorListener {
    /** [tag] names the part of the SDK that failed, for example `config` or `events`. */
    public fun onError(
        tag: String,
        error: Throwable,
    )
}

/** Receives log messages. Can be called on any thread. */
public fun interface TrafficalLogger {
    public fun log(
        level: LogLevel,
        message: String,
        error: Throwable?,
    )
}

public enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,

    /** Turns logging off. */
    NONE,
}

/** Receives changes of [TrafficalClient.state]. For Java; in Kotlin, collect the flow. */
public fun interface StateListener {
    public fun onStateChanged(state: TrafficalState)
}

/** Receives the result of an asynchronous call. For Java; in Kotlin, use the suspend function. */
public fun interface ResultCallback<T> {
    public fun onResult(result: T)
}

/**
 * Provides the device attributes for targeting.
 *
 * The client asks on start and whenever the app returns to the foreground, on a background thread.
 * The attributes stay on the device, unless a policy lists them for its events.
 */
public fun interface DeviceInfoProvider {
    public fun deviceInfo(): Map<String, Any?>
}

/** Tells the client whether the app is in the foreground. */
public interface LifecycleProvider {
    public val isInForeground: Boolean

    /** Registers the one listener of a client. `null` removes it. */
    public fun setListener(listener: Listener?)

    /** Can be called on any thread. */
    public interface Listener {
        public fun onForeground()

        public fun onBackground()
    }
}

/** Receives assignments. Runs on a background thread, one call at a time. */
public fun interface AssignmentLogger {
    public fun log(entry: AssignmentLogEntry)
}

/** One unit's allocation in one layer. */
public class AssignmentLogEntry
    @InternalTrafficalApi
    constructor(
        /** Unique ID of this entry. */
        public val id: String,
        public val type: AssignmentType,
        /** ISO 8601, in UTC. */
        public val timestamp: String,
        /** The project-level unit, usually the user. */
        public val unitKey: String,
        public val layerId: String,
        public val policyId: String,
        public val policyKey: String?,
        public val allocationId: String?,
        public val allocationName: String,
        public val allocationKey: String?,
        public val bucket: Int,
        /** Probability of the allocation at decision time. Adaptive policies only. */
        public val probability: Double?,
        /** Version of the model that chose the allocation. Contextual policies only. */
        public val modelVersion: String?,
        /** The context field the layer buckets on, if it is not the project's unit key. */
        public val layerUnitKey: String?,
        /** The value of [layerUnitKey]. */
        public val layerUnitKeyValue: String?,
        public val decisionId: String,
        /** The anonymous ID of this installation. */
        public val anonymousId: String?,
        public val configVersion: String?,
        /** The context fields that matched policies allow in events. */
        public val properties: Map<String, Any?>?,
        public val orgId: String,
        public val projectId: String,
        public val env: String,
        public val sdkName: String,
        public val sdkVersion: String,
    ) {
        override fun toString(): String =
            "AssignmentLogEntry(type=${type.wireName}, unitKey=$unitKey, policyId=$policyId, allocationName=$allocationName)"
    }

public enum class AssignmentType(
    /** The value other Traffical SDKs use. */
    public val wireName: String,
) {
    /** The unit was assigned. It may not have seen anything yet. */
    DECISION("decision"),

    /** The unit was exposed to the allocation. */
    EXPOSURE("exposure"),
}
