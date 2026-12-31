package io.traffical.android

import android.content.Context
import io.traffical.android.internal.ActiveConfig
import io.traffical.android.internal.AssignmentLogging
import io.traffical.android.internal.Attributions
import io.traffical.android.internal.ClientFiles
import io.traffical.android.internal.ClientHook
import io.traffical.android.internal.Decision
import io.traffical.android.internal.DecisionTools
import io.traffical.android.internal.ErrorReporter
import io.traffical.android.internal.HookDispatcher
import io.traffical.android.internal.Identity
import io.traffical.android.internal.IdentityStore
import io.traffical.android.internal.LevelFilter
import io.traffical.android.internal.SeenExposures
import io.traffical.android.internal.Snapshot
import io.traffical.android.internal.awaitUnlessCancelled
import io.traffical.android.internal.config.ConfigCache
import io.traffical.android.internal.config.ConfigFetcher
import io.traffical.android.internal.config.ConfigRepository
import io.traffical.android.internal.config.RefreshResult
import io.traffical.android.internal.config.RefreshScheduler
import io.traffical.android.internal.event.EventQueue
import io.traffical.android.internal.event.EventSender
import io.traffical.android.internal.fromOrgJson
import io.traffical.android.internal.isoNow
import io.traffical.android.internal.platform.Platform
import io.traffical.android.internal.platform.androidPlatform
import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.internal.event.EventFactory
import io.traffical.core.internal.event.EventIds
import io.traffical.core.internal.event.EventSource
import io.traffical.core.internal.event.Exposures
import io.traffical.core.internal.event.IsoTimestamp
import io.traffical.core.internal.json.JsonValues
import io.traffical.core.internal.number.Numbers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.util.Collections
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The entry point of the SDK. Create one per app and keep it for as long as the process lives.
 *
 * ```kotlin
 * val traffical = TrafficalClient(
 *     applicationContext,
 *     TrafficalClientOptions(orgId = "org_…", projectId = "proj_…", env = "production", apiKey = "traffical_pk_…"),
 * )
 * scope.launch { traffical.initialize() }
 *
 * val label = traffical.getString("checkout.button.label", default = "Buy now")
 * ```
 *
 * All parameters are resolved on the device, from a config that the client keeps up to date. Reads
 * therefore never wait for anything, and can be made on any thread, the main thread included.
 *
 * The network is not used before you call [initialize], or another function that waits for the
 * network. Events that you track until then are kept, and sent afterwards.
 *
 * The client never throws. If there is no config yet, or anything goes wrong, reads return the
 * default you pass in. [TrafficalClientOptions.Builder.onError] and [getDiagnostics] tell what
 * happened.
 */
public class TrafficalClient internal constructor(
    private val options: TrafficalClientOptions,
    private val platform: Platform,
    additionalHooks: List<ClientHook> = emptyList(),
) : Closeable {
    /** Returns right away. Stored data is read in the background. */
    public constructor(context: Context, options: TrafficalClientOptions) : this(options, androidPlatform(context))

    private val clock = platform.clock
    private val ids = EventIds(clock::nowMs)

    private val job = SupervisorJob()
    private val onUncaught = CoroutineExceptionHandler { _, error -> errors.report("internal", error) }

    /** Runs one thing at a time, in the order it was launched. */
    private val scope = CoroutineScope(job + onUncaught + platform.dispatcher.limitedParallelism(1))

    /** For callbacks of the app. A slow one must not hold up the client, so it is not [scope]. */
    private val callbackScope = CoroutineScope(SupervisorJob() + onUncaught + platform.dispatcher.limitedParallelism(1))

    /** For work that belongs to a single caller, who must not have to wait for others. */
    private val callerScope = CoroutineScope(SupervisorJob() + onUncaught + platform.dispatcher)

    private val errors: ErrorReporter =
        ErrorReporter(LevelFilter(options.logLevel, options.logger ?: platform.logger), options.onError, ::runCallback)

    private val source = EventSource(options.orgId, options.projectId, options.env, SDK_NAME, BuildConfig.VERSION_NAME)
    private val events = EventFactory(source)
    private val attributions = Attributions(options.attributionMode)

    private val files = ClientFiles(platform.storage, options)
    private val identityStore = IdentityStore(files.stableId, files.userId, errors)
    private val exposures = SeenExposures(files.exposures, options.exposureSessionTtlMs, clock)

    private val headers =
        mapOf(
            "Content-Type" to "application/json",
            "Authorization" to "Bearer ${options.apiKey}",
            "X-SDK-Name" to SDK_NAME,
            "X-SDK-Version" to BuildConfig.VERSION_NAME,
        )
    private val configs =
        ConfigRepository(
            cache = ConfigCache(files.config),
            localConfig = options.localConfig,
            fetcher = ConfigFetcher(platform.transport, options, headers),
            errors = errors,
            dispatcher = platform.dispatcher,
        )
    private val lifecycle = options.lifecycleProvider ?: platform.lifecycle
    private val refreshes =
        RefreshScheduler(
            scope = scope,
            clock = clock,
            intervalMs = options.refreshIntervalMs,
            isInForeground = { errors.contain("lifecycle", fallback = { true }) { lifecycle.isInForeground } },
            refresh = ::refresh,
        )
    private val queue =
        EventQueue(
            scope = scope,
            sender = EventSender(platform.transport, options, headers),
            file = files.events,
            clock = clock,
            errors = errors,
            batchSize = options.batchSize,
            flushIntervalMs = options.flushIntervalMs,
            isEnabled = !options.disableCloudEvents,
        )
    private val hooks: HookDispatcher =
        HookDispatcher(additionalHooks + listOfNotNull(options.assignmentLogger?.let(::assignmentLogging)), errors)

    /** Guards every change of the fields below. Reading them needs no lock. */
    private val lock = Any()

    @Volatile
    private var snapshot = Snapshot(DecisionTools(ids, clock))

    /** Who the user was at the last start, for events from the moments before that was known. */
    @Volatile
    private var storedIdentity = Identity()

    /** Completes when there is a config, which names the unit, or when there is no point in waiting for it any longer. */
    private val isUnitKeyKnown = CompletableDeferred<Unit>()

    /** Guards publishing the state. Not [lock], because collectors of the app can run right there. */
    private val stateLock = Any()

    @Volatile
    private var hasRefreshFailed = false

    @Volatile
    private var start: Deferred<Boolean>? = null

    @Volatile
    private var closing: Job? = null

    private val isSaveScheduled = AtomicBoolean()

    private val mutableState = MutableStateFlow(TrafficalState(TrafficalState.Status.NOT_READY, ConfigSource.NONE, null))
    private val mutableConfigVersion = MutableStateFlow<String?>(null)

    /** Whether a config is loaded, and where it came from. */
    public val state: StateFlow<TrafficalState> = mutableState.asStateFlow()

    /**
     * Version of the config in use. A change means that reads may return other values now. They also
     * may after [identify], [reset], [setContext], and similar calls, which do not change this.
     */
    public val configVersion: StateFlow<String?> = mutableConfigVersion.asStateFlow()

    private val loading: Job

    init {
        checkOptions()
        loading = scope.launch { load() }
        errors.contain("lifecycle") { lifecycle.setListener(LifecycleListener()) }
        scope.launch { errors.contain("network") { platform.network.start(::onNetworkAvailable) } }
    }

    // region Lifecycle

    /**
     * Fetches the config, and keeps it up to date from then on. Returns after the first attempt,
     * whether it succeeded or not.
     *
     * To show a screen as soon as there is any config, which can be the one from the last run, use
     * [waitForReady] instead.
     */
    public suspend fun initialize() {
        startOnce().awaitUnlessCancelled()
    }

    /**
     * Waits until a config is loaded, from the network, from the last run, or the one shipped with
     * the app. Calls [initialize] if you have not.
     *
     * @return `true` if there is one. `false` if the first attempt to get one failed, or if it took
     *   longer than [timeoutMs]. Reads return your defaults then, and the client keeps trying.
     */
    public suspend fun waitForReady(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Boolean {
        startOnce()
        withTimeoutOrNull(timeoutMs) { state.first { it.status != TrafficalState.Status.NOT_READY } }
        return state.value.hasConfig
    }

    /** Fetches the config now. Returns `true` if the client has the latest one afterwards. */
    public suspend fun refreshConfig(): Boolean {
        startOnce()
        return refreshes.refreshNow()
    }

    /** Sends all waiting events now, also before [initialize]. Events that cannot be sent stay in the queue. */
    public suspend fun flushEvents() {
        scope
            .async {
                isUnitKeyKnown.complete(Unit)
                queue.awaitSubmitted()
                queue.flush(isUrgent = true)
            }.awaitUnlessCancelled()
    }

    /**
     * Stops all background work. Returns right away. If the client was initialized, it tries to send
     * the waiting events for another five seconds. What is left is stored for the next client.
     *
     * Reads keep working with the last config. Most apps never need to call this.
     */
    override fun close() {
        closeOnce(DEFAULT_TIMEOUT_MS)
    }

    /** Like [close], but waits for the waiting events to be sent, for [timeoutMs] at most. */
    public suspend fun closeAndFlush(timeoutMs: Long = DEFAULT_TIMEOUT_MS) {
        closeOnce(timeoutMs).join()
    }

    // endregion

    // region Reading parameters

    /**
     * The value of a string parameter, or [default] if it is not known.
     *
     * Reading a value counts as showing it: the first read tracks an exposure, unless you turned
     * off [TrafficalClientOptions.Builder.exposureOnEvaluate].
     *
     * @param context more facts for targeting, for this call only
     */
    @JvmOverloads
    public fun getString(
        key: String,
        default: String,
        context: Map<String, Any?> = emptyMap(),
    ): String = getStringDetails(key, default, context).value

    /** The value of a boolean parameter, or [default] if it is not known. See [getString]. */
    @JvmOverloads
    public fun getBoolean(
        key: String,
        default: Boolean,
        context: Map<String, Any?> = emptyMap(),
    ): Boolean = getBooleanDetails(key, default, context).value

    /** The value of a number parameter, or [default] if it is not known, has a fraction, or does not fit. See [getString]. */
    @JvmOverloads
    public fun getInt(
        key: String,
        default: Int,
        context: Map<String, Any?> = emptyMap(),
    ): Int = getIntDetails(key, default, context).value

    /** The value of a number parameter, or [default] if it is not known, has a fraction, or does not fit. See [getString]. */
    @JvmOverloads
    public fun getLong(
        key: String,
        default: Long,
        context: Map<String, Any?> = emptyMap(),
    ): Long = getLongDetails(key, default, context).value

    /** The value of a number parameter, or [default] if it is not known. See [getString]. */
    @JvmOverloads
    public fun getDouble(
        key: String,
        default: Double,
        context: Map<String, Any?> = emptyMap(),
    ): Double = getDoubleDetails(key, default, context).value

    /** The value of a JSON parameter that is an object, or [default] if it is not known. See [getString]. */
    @JvmOverloads
    public fun getJsonObject(
        key: String,
        default: Map<String, Any?>,
        context: Map<String, Any?> = emptyMap(),
    ): Map<String, Any?> = getJsonObjectDetails(key, default, context).value

    /** The value of a JSON parameter that is an array, or [default] if it is not known. See [getString]. */
    @JvmOverloads
    public fun getJsonArray(
        key: String,
        default: List<Any?>,
        context: Map<String, Any?> = emptyMap(),
    ): List<Any?> = getJsonArrayDetails(key, default, context).value

    /** Like [getString], and tells how the value came about. */
    @JvmOverloads
    public fun getStringDetails(
        key: String,
        default: String,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<String> = read(key, default, context, { it as? String }) { it }

    /** Like [getBoolean], and tells how the value came about. */
    @JvmOverloads
    public fun getBooleanDetails(
        key: String,
        default: Boolean,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<Boolean> = read(key, default, context, { it as? Boolean }) { it }

    /** Like [getInt], and tells how the value came about. */
    @JvmOverloads
    public fun getIntDetails(
        key: String,
        default: Int,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<Int> = read(key, default, context, { it as? Double }, Numbers::intOrNull)

    /** Like [getLong], and tells how the value came about. */
    @JvmOverloads
    public fun getLongDetails(
        key: String,
        default: Long,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<Long> = read(key, default, context, { it as? Double }, Numbers::longOrNull)

    /** Like [getDouble], and tells how the value came about. */
    @JvmOverloads
    public fun getDoubleDetails(
        key: String,
        default: Double,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<Double> = read(key, default, context, { it as? Double }) { it }

    /** Like [getJsonObject], and tells how the value came about. */
    @JvmOverloads
    public fun getJsonObjectDetails(
        key: String,
        default: Map<String, Any?>,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<Map<String, Any?>> =
        read(key, default, context, { it as? Map<*, *> }) {
            @Suppress("UNCHECKED_CAST")
            it as Map<String, Any?>
        }

    /** Like [getJsonArray], and tells how the value came about. */
    @JvmOverloads
    public fun getJsonArrayDetails(
        key: String,
        default: List<Any?>,
        context: Map<String, Any?> = emptyMap(),
    ): ParameterDetails<List<Any?>> = read(key, default, context, { it as? List<Any?> }) { it }

    /**
     * Resolves several parameters at once, with the metadata of the decision.
     *
     * This does not track an exposure. Call [trackExposure] with the result when the user actually
     * sees the values. Calling it again with the same arguments returns the same decision.
     *
     * @param context more facts for targeting, for this call only
     * @param defaults the parameters to resolve, each with the value to use if it is not known
     */
    public fun decide(
        context: Map<String, Any?>,
        defaults: Map<String, Any?>,
    ): DecisionResult {
        val snapshot = snapshot
        warnIfNotStarted(snapshot)
        // Java callers can pass null.
        var known = defaults.orEmpty()
        return errors.contain(
            tag = "decide",
            counter = errors.resolutionErrors,
            fallback = { snapshot.unresolved(known, DecisionReason.ERROR) },
        ) {
            // A default that is no JSON value is still what the caller wants to get back.
            known = JsonValues.normalizeMap(known, ::fromOrgJson) { _, value -> value }
            val decision = snapshot.decide(callContext(context), known)
            onDecision(decision)
            decision.result
        }
    }

    /** Resolves several parameters at once. See the other overload. */
    public fun decide(defaults: Map<String, Any?>): DecisionResult = decide(emptyMap(), defaults)

    /** Resolves several parameters at once, and returns only their values. Tracks no exposure. See [decide]. */
    public fun getParams(
        context: Map<String, Any?>,
        defaults: Map<String, Any?>,
    ): Map<String, Any?> = decide(context, defaults).assignments

    /** Resolves several parameters at once, and returns only their values. Tracks no exposure. See [decide]. */
    public fun getParams(defaults: Map<String, Any?>): Map<String, Any?> = getParams(emptyMap(), defaults)

    // endregion

    // region Tracking

    /**
     * Records that the user has seen the values of [decision]. Call it when they are on screen, not
     * when they are resolved. The same exposure is only tracked once per session.
     */
    public fun trackExposure(decision: DecisionResult) {
        if (closing != null) return
        errors.contain("exposure") {
            val layers = Exposures.newlyExposed(decision) { !options.deduplicateExposures || exposures.markIfNew(it) }
            if (layers.isEmpty()) return
            hooks.notify { it.onExposure(decision, layers) }
            val timestamp = clock.isoNow()
            submit(decision.metadata.unitKeyValue) { events.exposure(ids.exposure(), timestamp, decision, layers) }
            scheduleSavingExposures()
        }
    }

    /**
     * Records that something happened, such as a click or a purchase.
     *
     * The event belongs to the current user. If you pass a user or another unit with the context of
     * every single read, say here whose event it is, with [TrackOptions.decisionId] or
     * [TrackOptions.unitKey].
     *
     * @param event the name of the event, as metrics refer to it
     * @param properties details of the event. A number named `value` is what metrics add up.
     */
    @JvmOverloads
    public fun track(
        event: String,
        properties: Map<String, Any?>? = null,
        options: TrackOptions? = null,
    ) {
        if (closing != null) return
        errors.contain("track") {
            require(event.isNotBlank()) { "the event name is blank" }
            val timestamp = clock.isoNow()
            val details = properties?.let { normalize(it) }
            val values = options?.values?.filterValues { Numbers.finiteOrNull(it) != null }
            val decisionId = options?.decisionId
            val unitKey =
                options?.unitKey?.takeIf { it.isNotEmpty() }
                    ?: decisionId?.let(attributions::unitKeyOf)
                    // Before that, it takes a guess what the unit is.
                    ?: snapshot.takeIf { it.config != null }?.unitKey
            // Now, and not when the event is built: later decisions had no part in it.
            val attribution = unitKey?.let { attributions.find(it, decisionId) }.orEmpty()
            hooks.notify { it.onTrack(event, details) }
            submit(unitKey) { unit ->
                events.track(
                    id = ids.track(),
                    timestamp = timestamp,
                    unitKey = unit,
                    event = event,
                    properties = details,
                    decisionId = decisionId,
                    value = Numbers.finiteOrNull(options?.value ?: details?.get("value")),
                    values = values,
                    attribution = attribution,
                    eventTimestamp = options?.eventTimeMs?.let(IsoTimestamp::format),
                )
            }
        }
    }

    // endregion

    // region Identity and context

    /**
     * Sets the user. From now on, users are assigned and events are attributed by [userId] and no
     * longer by the anonymous ID. It is remembered until [identify] or [reset] is called again.
     *
     * This replaces a user ID that was set with [setContext]. All other facts in the context stay, so
     * call [setContext] as well if they are about the user.
     */
    public fun identify(userId: String) {
        errors.contain("identify") {
            require(userId.isNotBlank()) { "the user ID is blank" }
            setUser(userId)
        }
    }

    /** Forgets the user, for example on logout, and goes back to the anonymous ID. For the context, see [identify]. */
    public fun reset() {
        errors.contain("identify") { setUser(null) }
    }

    /** The anonymous ID of this installation, or `null` in the first moments, before it was read from disk. */
    public fun getStableId(): String? = snapshot.identity.stableId

    /**
     * Sets facts about the user for targeting, such as their plan or country. They are part of
     * every read from then on, and replace all that were set before.
     */
    public fun setContext(context: Map<String, Any?>) {
        errors.contain("context") {
            val next = normalize(context)
            update { it.withContext(next) }
        }
    }

    /** Like [setContext], but keeps the facts that [context] does not mention. */
    public fun updateContext(context: Map<String, Any?>) {
        errors.contain("context") {
            val changes = normalize(context)
            update { it.withContextChanges(changes) }
        }
    }

    // endregion

    // region Overrides and diagnostics

    /** Forces parameters to a value, for development and testing. Adds to the overrides that are set already. */
    public fun applyOverrides(overrides: Map<String, Any?>) {
        errors.contain("overrides") {
            val changes = normalize(overrides)
            update { it.with(overrides = Collections.unmodifiableMap(it.overrides + changes)) }
        }
    }

    public fun clearOverrides() {
        update { if (it.overrides.isEmpty()) it else it.with(overrides = emptyMap()) }
    }

    public fun getOverrides(): Map<String, Any?> = snapshot.overrides

    public fun getDiagnostics(): TrafficalDiagnostics =
        TrafficalDiagnostics(
            resolutionErrors = errors.resolutionErrors.get(),
            rejectedBundles = errors.rejectedBundles.get(),
            sideEffectErrors = errors.sideEffectErrors.get(),
            droppedEvents = queue.dropped.get(),
            queuedEvents = queue.size,
            lastError = errors.lastError,
        )

    // endregion

    // region For Java

    /** [initialize] for Java. The callback runs on the main thread, unless you pass an executor. */
    @JvmOverloads
    public fun initializeAsync(
        callback: Runnable? = null,
        executor: Executor? = null,
    ) {
        callAsync(executor, callback?.let { ResultCallback<Unit> { _ -> it.run() } }) { initialize() }
    }

    /** [waitForReady] for Java. The callback runs on the main thread, unless you pass an executor. */
    @JvmOverloads
    public fun waitForReadyAsync(
        timeoutMs: Long,
        callback: ResultCallback<Boolean>,
        executor: Executor? = null,
    ) {
        callAsync(executor, callback) { waitForReady(timeoutMs) }
    }

    /** [refreshConfig] for Java. The callback runs on the main thread, unless you pass an executor. */
    @JvmOverloads
    public fun refreshConfigAsync(
        callback: ResultCallback<Boolean>? = null,
        executor: Executor? = null,
    ) {
        callAsync(executor, callback) { refreshConfig() }
    }

    /** [flushEvents] for Java. The callback runs on the main thread, unless you pass an executor. */
    @JvmOverloads
    public fun flushEventsAsync(
        callback: Runnable? = null,
        executor: Executor? = null,
    ) {
        callAsync(executor, callback?.let { ResultCallback<Unit> { _ -> it.run() } }) { flushEvents() }
    }

    /**
     * [state] for Java. The listener gets the current state first, then every change. It runs on the
     * main thread, unless you pass an executor. Close the result to remove it.
     */
    @JvmOverloads
    public fun addStateListener(
        listener: StateListener,
        executor: Executor? = null,
    ): Closeable {
        val isRemoved = AtomicBoolean()
        val collecting =
            callerScope.launch {
                state
                    .transformWhile {
                        emit(it)
                        it.status != TrafficalState.Status.CLOSED
                    }.collect { deliver(executor) { if (!isRemoved.get()) listener.onStateChanged(it) } }
            }
        return Closeable {
            isRemoved.set(true)
            collecting.cancel()
        }
    }

    private fun <T> callAsync(
        executor: Executor?,
        callback: ResultCallback<T>?,
        call: suspend () -> T,
    ) {
        callerScope.launch {
            val result = call()
            if (callback != null) deliver(executor) { callback.onResult(result) }
        }
    }

    private fun deliver(
        executor: Executor?,
        call: () -> Unit,
    ) {
        errors.contain("callback") { (executor ?: platform.mainExecutor).execute { errors.contain("callback", call) } }
    }

    // endregion

    // region Implementation

    /**
     * @param cast returns `null` if the value has another type than the getter
     * @param convert returns `null` if the value has the right type, but does not fit
     */
    private inline fun <V : Any, T : Any> read(
        key: String,
        default: T,
        context: Map<String, Any?>,
        cast: (Any) -> V?,
        convert: (V) -> T?,
    ): ParameterDetails<T> {
        val snapshot = snapshot
        warnIfNotStarted(snapshot)
        return errors.contain(
            tag = "read",
            counter = errors.resolutionErrors,
            fallback = { ParameterDetails(key, default, DecisionReason.ERROR, ParameterError.GENERAL, null, null) },
        ) {
            val read = snapshot.read(key, callContext(context))
            val typed = read.value?.let(cast)
            val value = typed?.let(convert)
            val isMismatch = read.value != null && value == null
            if (isMismatch) errors.warnOnce("The value of the parameter $key does not have the type of the getter that reads it.")
            read.decision?.let {
                onDecision(it)
                // With the wrong getter, nobody gets to see any value. A number that does not fit is
                // different: it can be in one allocation only, which would lose its users.
                if (options.exposureOnEvaluate && (read.value == null || typed != null)) trackExposure(it.result)
            }
            ParameterDetails(
                key = key,
                value = value ?: default,
                reason = read.reason,
                error = if (isMismatch) ParameterError.TYPE_MISMATCH else read.error.takeIf { value == null },
                layer = read.layer,
                decision = read.decision?.result,
            )
        }
    }

    private fun normalize(values: Map<String, Any?>): Map<String, Any?> =
        JsonValues.normalizeMap(values, ::fromOrgJson) { key, _ ->
            errors.warnOnce("The value of $key is ignored. It cannot be written as JSON, or is too large.")
            JsonValues.UNSUPPORTED
        }

    private fun callContext(context: Map<String, Any?>): Map<String, Any?> = hooks.beforeDecision(normalize(context))

    /** Call for every use of a decision. */
    private fun onDecision(decision: Decision) {
        if (closing != null) return
        val result = decision.result
        attributions.record(result)
        if (!decision.isNew) return
        hooks.notify { it.onDecision(result) }
        if (options.trackDecisions) submit(result.metadata.unitKeyValue) { events.decision(result) }
    }

    /** Queues an event for [unitKey]. If that is `null`, for whoever is the user right now, as soon as that is known. */
    private fun submit(
        unitKey: String?,
        build: (unitKey: String) -> Map<String, Any?>,
    ) {
        if (options.disableCloudEvents) return
        val then = snapshot
        val awaited = isUnitKeyKnown.takeIf { unitKey == null && then.isUnitKeyUncertain }
        queue.submit(awaited) {
            val unit = unitKey ?: then.with(config = snapshot.config, identity = then.identity.completedBy(storedIdentity)).unitKey
            // The server refuses events without a unit.
            unit?.takeIf { it.isNotEmpty() }?.let(build)
        }
    }

    private suspend fun load() {
        try {
            val readingDeviceInfo = readDeviceInfo()
            storedIdentity = identityStore.load()
            val config = configs.loadStored()
            val user = snapshot.identity
            // They belong to the session of the stored user.
            if (!user.isSetByApp || user.userId == storedIdentity.userId) errors.contain("exposure.storage") { exposures.load() }
            // Conditions can ask for it, so it should be there first. But it may never come.
            withTimeoutOrNull(DEVICE_INFO_TIMEOUT_MS) { readingDeviceInfo.join() }
            // Both at once: a config without the identity would assign nobody.
            update { it.with(config = config, identity = it.identity.completedBy(storedIdentity)) }
            if (config != null) {
                isUnitKeyKnown.complete(Unit)
                onConfigChanged()
            }
        } finally {
            queue.load()
        }
    }

    /** Storage may not have been there at the start. */
    private suspend fun completeIdentity() {
        loading.join()
        if (identityStore.isComplete) return
        storedIdentity = identityStore.load()
        update { it.with(identity = it.identity.completedBy(storedIdentity)) }
        snapshot.identity.let { if (it.isSetByApp) identityStore.saveUserId(it.userId) }
    }

    /** Not in [scope] alone, because the app can provide it, and take its time. */
    private fun readDeviceInfo(): Job =
        scope.launch(platform.dispatcher) {
            errors.contain("device-info") {
                val deviceInfo = normalize((options.deviceInfoProvider ?: platform.deviceInfo).deviceInfo())
                update { if (it.deviceInfo == deviceInfo) it else it.with(deviceInfo = deviceInfo) }
            }
        }

    private fun startOnce(): Deferred<Boolean> =
        synchronized(lock) {
            start ?: scope
                .async {
                    hooks.notify { it.onInitialize() }
                    queue.start()
                    refreshes.refreshNow().also { refreshes.start() }
                }.also { start = it }
        }

    private suspend fun refresh(): RefreshResult {
        // A stored config must never replace one from the network.
        loading.join()
        val result =
            configs.refresh { config ->
                hasRefreshFailed = false
                update { it.with(config = config) }
                onConfigChanged()
            }
        hasRefreshFailed = result.failure != null
        isUnitKeyKnown.complete(Unit)
        publishState()
        return result
    }

    private fun onConfigChanged() {
        publishState()
        hooks.notify { it.onConfigUpdate(state.value) }
    }

    private fun publishState() {
        synchronized(stateLock) {
            val config: ActiveConfig? = snapshot.config
            val status =
                when {
                    closing != null -> TrafficalState.Status.CLOSED
                    config == null && hasRefreshFailed -> TrafficalState.Status.ERROR
                    config == null -> TrafficalState.Status.NOT_READY
                    hasRefreshFailed -> TrafficalState.Status.STALE
                    else -> TrafficalState.Status.READY
                }
            mutableState.value = TrafficalState(status, config?.source ?: ConfigSource.NONE, config?.bundle?.version)
            mutableConfigVersion.value = config?.bundle?.version
        }
    }

    private inline fun update(change: (Snapshot) -> Snapshot) {
        synchronized(lock) { snapshot = change(snapshot) }
    }

    private fun setUser(userId: String?) {
        val before = snapshot.identity
        update { it.withUser(userId) }
        if (before.userId != userId) {
            // Another user, another session.
            exposures.clear()
            scheduleSavingExposures()
        }
        // Whatever the user is by then: several changes in a row must not overtake each other.
        scope.launch { identityStore.saveUserId(snapshot.identity.userId) }
    }

    private fun scheduleSavingExposures() {
        if (!isSaveScheduled.compareAndSet(false, true)) return
        scope.launch {
            // A screen usually exposes several things at once.
            delay(EXPOSURE_SAVE_DELAY_MS)
            isSaveScheduled.set(false)
            saveExposures()
        }
    }

    private fun saveExposures() = errors.contain("exposure.storage") { exposures.save() }

    private fun closeOnce(timeoutMs: Long): Job {
        val finishing =
            synchronized(lock) {
                closing?.let { return it }
                scope.launch { finish(timeoutMs) }.also { closing = it }
            }
        // On completion, so that nothing else gets to run in between.
        finishing.invokeOnCompletion { job.cancel() }
        errors.contain("lifecycle") { lifecycle.setListener(null) }
        refreshes.pause()
        hooks.notify { it.onClose() }
        publishState()
        return finishing
    }

    private suspend fun finish(timeoutMs: Long) {
        errors.contain("network") { platform.network.stop() }
        isUnitKeyKnown.complete(Unit)
        queue.awaitSubmitted()
        if (start != null) withTimeoutOrNull(timeoutMs) { queue.flush(isUrgent = true) }
        saveExposures()
        queue.close()
    }

    private fun onNetworkAvailable() {
        refreshes.onNetworkAvailable()
        scope.launch { queue.onNetworkAvailable() }
    }

    private inner class LifecycleListener : LifecycleProvider.Listener {
        override fun onForeground() {
            // The user may have changed the language or the time zone meanwhile.
            readDeviceInfo()
            scope.launch {
                completeIdentity()
                queue.onForeground()
            }
            refreshes.resume()
        }

        override fun onBackground() {
            refreshes.pause()
            scope.launch {
                isUnitKeyKnown.complete(Unit)
                saveExposures()
                if (start != null) {
                    queue.flush(isUrgent = false)
                } else if (queue.size > 0) {
                    errors.warnOnce("Events are waiting to be sent, but initialize() has not been called.")
                }
            }
        }
    }

    private fun assignmentLogging(logger: AssignmentLogger): ClientHook =
        AssignmentLogging(
            logger = logger,
            source = source,
            ids = ids,
            clock = clock,
            anonymousId = { snapshot.identity.stableId },
            isDeduplicated = options.deduplicateAssignmentLogger,
            runCallback = ::runCallback,
        )

    private fun runCallback(call: () -> Unit) {
        callbackScope.launch { errors.contain("callback", call) }
    }

    private fun checkOptions() {
        val blank =
            listOf("orgId" to options.orgId, "projectId" to options.projectId, "env" to options.env, "apiKey" to options.apiKey)
                .filter { it.second.isBlank() }
                .map { it.first }
        if (blank.isNotEmpty()) errors.report("options", IllegalArgumentException("blank: ${blank.joinToString()}"))
    }

    private fun warnIfNotStarted(snapshot: Snapshot) {
        if (start == null && snapshot.config == null) errors.warnOnce("Reading parameters, but initialize() has not been called.")
    }

    // endregion

    private companion object {
        private const val SDK_NAME = "android"
        private const val DEFAULT_TIMEOUT_MS = 5_000L
        private const val EXPOSURE_SAVE_DELAY_MS = 500L
        private const val DEVICE_INFO_TIMEOUT_MS = 1_000L
    }
}
