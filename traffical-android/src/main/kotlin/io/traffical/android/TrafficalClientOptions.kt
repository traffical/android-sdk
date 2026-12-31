package io.traffical.android

/**
 * Configuration of a [TrafficalClient]. Immutable.
 *
 * ```kotlin
 * val options = TrafficalClientOptions(
 *     orgId = "org_…",
 *     projectId = "proj_…",
 *     env = "production",
 *     apiKey = "traffical_pk_…",
 * ) {
 *     refreshIntervalMs = 30_000
 * }
 * ```
 *
 * From Java, use [Builder].
 */
public class TrafficalClientOptions private constructor(
    builder: Builder,
) {
    /** For Kotlin. Everything in [Builder] can be set in [configure]. */
    public constructor(
        orgId: String,
        projectId: String,
        env: String,
        apiKey: String,
        configure: Builder.() -> Unit = {},
    ) : this(Builder(orgId, projectId, env, apiKey).apply(configure))

    // Java callers can pass null. The client then reports the option as blank.
    public val orgId: String = builder.orgId.orEmpty()
    public val projectId: String = builder.projectId.orEmpty()
    public val env: String = builder.env.orEmpty()

    /** Without surrounding white space, which would make it an invalid HTTP header. */
    public val apiKey: String = builder.apiKey.orEmpty().trim()

    /** See [Builder.baseUrl]. */
    public val baseUrl: String = builder.baseUrl.orEmpty().trimEnd('/')

    /** See [Builder.localConfig]. */
    public val localConfig: String? = builder.localConfig

    /** See [Builder.refreshIntervalMs]. */
    public val refreshIntervalMs: Long = builder.refreshIntervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    /** See [Builder.flushIntervalMs]. */
    public val flushIntervalMs: Long = builder.flushIntervalMs.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS)

    /** See [Builder.batchSize]. */
    public val batchSize: Int = builder.batchSize.coerceIn(1, MAX_BATCH_SIZE)

    /** See [Builder.configTimeoutMs]. */
    public val configTimeoutMs: Long = builder.configTimeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)

    /** See [Builder.eventsTimeoutMs]. */
    public val eventsTimeoutMs: Long = builder.eventsTimeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)

    /** See [Builder.trackDecisions]. */
    public val trackDecisions: Boolean = builder.trackDecisions

    /** See [Builder.exposureOnEvaluate]. */
    public val exposureOnEvaluate: Boolean = builder.exposureOnEvaluate

    /** See [Builder.deduplicateExposures]. */
    public val deduplicateExposures: Boolean = builder.deduplicateExposures

    /** See [Builder.exposureSessionTtlMs]. */
    public val exposureSessionTtlMs: Long = builder.exposureSessionTtlMs.coerceAtLeast(0)

    /** See [Builder.attributionMode]. */
    public val attributionMode: AttributionMode = builder.attributionMode

    /** See [Builder.disableCloudEvents]. */
    public val disableCloudEvents: Boolean = builder.disableCloudEvents

    /** See [Builder.assignmentLogger]. */
    public val assignmentLogger: AssignmentLogger? = builder.assignmentLogger

    /** See [Builder.deduplicateAssignmentLogger]. */
    public val deduplicateAssignmentLogger: Boolean = builder.deduplicateAssignmentLogger

    /** See [Builder.deviceInfoProvider]. */
    public val deviceInfoProvider: DeviceInfoProvider? = builder.deviceInfoProvider

    /** See [Builder.lifecycleProvider]. */
    public val lifecycleProvider: LifecycleProvider? = builder.lifecycleProvider

    /** See [Builder.onError]. */
    public val onError: ErrorListener? = builder.onError

    /** See [Builder.logger]. */
    public val logger: TrafficalLogger? = builder.logger

    /** See [Builder.logLevel]. */
    public val logLevel: LogLevel = builder.logLevel

    /** Leaves out the API key, so that logging the options is safe. */
    override fun toString(): String = "TrafficalClientOptions(orgId=$orgId, projectId=$projectId, env=$env, baseUrl=$baseUrl)"

    /** Numbers outside their valid range are moved to the nearest valid value. */
    public class Builder(
        internal val orgId: String,
        internal val projectId: String,
        internal val env: String,
        internal val apiKey: String,
    ) {
        /** Where the config is fetched from and events are sent to. */
        public var baseUrl: String = DEFAULT_BASE_URL

        /**
         * A config bundle as JSON, usually shipped in the app's assets. It is used until a config
         * has been fetched for the first time, so a first launch without network is covered too.
         */
        public var localConfig: String? = null

        /** Time between two config refreshes while the app is in the foreground. Default: 60 s. */
        public var refreshIntervalMs: Long = 60_000

        /** Longest time an event waits before it is sent. Default: 30 s. */
        public var flushIntervalMs: Long = 30_000

        /** Number of waiting events that triggers sending right away. Default: 10. */
        public var batchSize: Int = 10

        /** Timeout of a config request. Default: 10 s. */
        public var configTimeoutMs: Long = 10_000

        /** Timeout of a request that sends events. Default: 10 s. */
        public var eventsTimeoutMs: Long = 10_000

        /** Whether to send decision events, which intent-to-treat analysis needs. Default: `true`. */
        public var trackDecisions: Boolean = true

        /**
         * Whether the typed getters, such as [TrafficalClient.getString], track an exposure. Turn it
         * off if you read values long before the user sees them. Default: `true`.
         */
        public var exposureOnEvaluate: Boolean = true

        /** Whether to track the same exposure only once per session. Default: `true`. */
        public var deduplicateExposures: Boolean = true

        /** How long an exposure counts as already tracked. Default: 30 min. */
        public var exposureSessionTtlMs: Long = 30 * 60_000

        /** Which policies a tracked event is credited to. Default: [AttributionMode.CUMULATIVE]. */
        public var attributionMode: AttributionMode = AttributionMode.CUMULATIVE

        /** Whether to send no events to Traffical at all. The [assignmentLogger] still runs. Default: `false`. */
        public var disableCloudEvents: Boolean = false

        /**
         * Receives every assignment, for apps that log them to their own warehouse. Assignments that
         * come from reading a parameter inside of the logger are left out.
         */
        public var assignmentLogger: AssignmentLogger? = null

        /**
         * Whether the [assignmentLogger] gets the same assignment only once per process. If not, it
         * gets one for every new decision, and one for every exposure, for which
         * [deduplicateExposures] applies. Default: `true`.
         */
        public var deduplicateAssignmentLogger: Boolean = true

        /** Replaces the device attributes that the SDK adds to every context. */
        public var deviceInfoProvider: DeviceInfoProvider? = null

        /** Replaces the detection of foreground and background. */
        public var lifecycleProvider: LifecycleProvider? = null

        /** Receives every error the SDK contains. The same error is reported once. */
        public var onError: ErrorListener? = null

        /** Receives log messages instead of Logcat. */
        public var logger: TrafficalLogger? = null

        /** Messages below this level are not logged. Default: [LogLevel.WARN]. */
        public var logLevel: LogLevel = LogLevel.WARN

        public fun build(): TrafficalClientOptions = TrafficalClientOptions(this)
    }

    public companion object {
        public const val DEFAULT_BASE_URL: String = "https://sdk.traffical.io"

        private const val MIN_INTERVAL_MS = 1_000L
        private const val MAX_INTERVAL_MS = 86_400_000L
        private const val MIN_TIMEOUT_MS = 100L
        private const val MAX_TIMEOUT_MS = 300_000L
        private const val MAX_BATCH_SIZE = 100
    }
}

/** Which policies a tracked event is credited to. */
public enum class AttributionMode {
    /** All policies the unit has been assigned to since the client was created. */
    CUMULATIVE,

    /** Only those of the decision that [TrackOptions.decisionId] names. */
    DECISION,
}
