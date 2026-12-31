package io.traffical.android

/** Optional details of a tracked event. */
public class TrackOptions
    @JvmOverloads
    constructor(
        /** The decision the event belongs to: [io.traffical.core.DecisionResult.decisionId]. */
        public val decisionId: String? = null,
        /** The unit the event belongs to. Default: the unit of the decision, else the current user. */
        public val unitKey: String? = null,
        /** The number to optimize or measure, such as revenue. Default: a numeric property named `value`. */
        public val value: Double? = null,
        /** Several named numbers, for policies that optimize more than one. */
        public val values: Map<String, Double>? = null,
        /** When the event happened, in milliseconds since the epoch, if that was not just now. */
        public val eventTimeMs: Long? = null,
    )
