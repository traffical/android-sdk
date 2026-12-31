package io.traffical.core

import io.traffical.core.internal.number.Numbers

/** Why a decision has the values it has. */
public enum class DecisionReason(
    /** The value other Traffical SDKs use for the same reason. */
    public val wireName: String,
) {
    /** At least one policy matched the unit. */
    RESOLVED("resolved"),

    /** A config was available, but no policy matched. Values are parameter or caller defaults. */
    DEFAULT("default"),

    /** No config was available yet. Values are the caller's defaults. */
    NO_BUNDLE("no-bundle"),

    /** Resolution failed and was contained. Values are the caller's defaults. */
    ERROR("error"),
}

/**
 * The parameter values for one unit, and how they came about.
 *
 * Keep it around until the values are on screen, then pass it to `trackExposure`.
 */
public class DecisionResult
    @InternalTrafficalApi
    constructor(
        /** Links exposures and tracked events to this decision. */
        public val decisionId: String,
        /**
         * Value per requested parameter. Read-only.
         *
         * Numbers are always `Double`, also where the default was an `Int`. The typed getters of
         * this class convert them.
         */
        public val assignments: Map<String, Any?>,
        public val metadata: DecisionMetadata,
    ) {
        /** The value of [key] if it is a string, otherwise [default]. */
        public fun getString(
            key: String,
            default: String,
        ): String = assignments[key] as? String ?: default

        /** The value of [key] if it is a boolean, otherwise [default]. */
        public fun getBoolean(
            key: String,
            default: Boolean,
        ): Boolean = assignments[key] as? Boolean ?: default

        /** The value of [key], or [default] if it is not a whole number or does not fit. */
        public fun getInt(
            key: String,
            default: Int,
        ): Int = (assignments[key] as? Double)?.let { Numbers.intOrNull(it) } ?: default

        /** The value of [key], or [default] if it is not a whole number or does not fit. */
        public fun getLong(
            key: String,
            default: Long,
        ): Long = (assignments[key] as? Double)?.let { Numbers.longOrNull(it) } ?: default

        /** The value of [key] if it is a number, otherwise [default]. */
        public fun getDouble(
            key: String,
            default: Double,
        ): Double = assignments[key] as? Double ?: default

        /** The value of [key] if it is a JSON object, otherwise [default]. */
        @Suppress("UNCHECKED_CAST")
        public fun getJsonObject(
            key: String,
            default: Map<String, Any?>,
        ): Map<String, Any?> = assignments[key] as? Map<String, Any?> ?: default

        /** The value of [key] if it is a JSON array, otherwise [default]. */
        public fun getJsonArray(
            key: String,
            default: List<Any?>,
        ): List<Any?> = assignments[key] as? List<Any?> ?: default

        override fun toString(): String =
            "DecisionResult(decisionId=$decisionId, reason=${metadata.reason.wireName}, assignments=$assignments)"
    }

/** How a [DecisionResult] was made. */
public class DecisionMetadata
    @InternalTrafficalApi
    constructor(
        /** When the decision was made, as ISO 8601 in UTC. */
        public val timestamp: String,
        /** The value the unit was bucketed on, or an empty string if there was none. */
        public val unitKeyValue: String,
        /** One entry per layer of the config, including layers nobody asked a parameter of. */
        public val layers: List<LayerResolution>,
        /** The context fields that matched policies allow in events, or `null` if there are none. */
        public val filteredContext: Map<String, Any?>?,
        /** Version of the config the decision was made with. */
        public val configVersion: String?,
        public val reason: DecisionReason,
    ) {
        /** Leaves out the unit, so that user IDs do not end up in logs. */
        override fun toString(): String = "DecisionMetadata(reason=${reason.wireName}, configVersion=$configVersion, layers=$layers)"
    }

/** What a single layer resolved to. */
public class LayerResolution
    @InternalTrafficalApi
    constructor(
        public val layerId: String,
        /** The unit's bucket in this layer, or -1 if the unit could not be bucketed. */
        public val bucket: Int,
        /** The matched policy, or `null` if none matched. */
        public val policyId: String? = null,
        public val policyKey: String? = null,
        public val allocationId: String? = null,
        public val allocationName: String? = null,
        public val allocationKey: String? = null,
        /** The context field this layer buckets on, if it is not the project's unit key. */
        public val unitKey: String? = null,
        /** The value of [unitKey]. Set whenever [unitKey] is. */
        public val unitKeyValue: String? = null,
        /** Probability of the chosen allocation at decision time. Adaptive policies only. */
        public val probability: Double? = null,
        /** Version of the model that chose the allocation. Contextual policies only. */
        public val modelVersion: String? = null,
        /** `true` if the decision asked for no parameter of this layer. Such a layer is never exposed. */
        public val attributionOnly: Boolean = false,
        /** The entity a per-entity policy resolved for. */
        @property:InternalTrafficalApi
        public val entityId: String? = null,
    ) {
        override fun toString(): String =
            "LayerResolution(layerId=$layerId, bucket=$bucket, policyId=$policyId, allocationName=$allocationName, " +
                "attributionOnly=$attributionOnly)"
    }
