package io.traffical.android

import io.traffical.android.internal.Clock
import io.traffical.android.internal.HttpRequest
import io.traffical.android.internal.HttpResponse
import io.traffical.android.internal.HttpTransport
import io.traffical.android.internal.platform.NetworkMonitor
import io.traffical.android.internal.platform.Platform
import io.traffical.android.internal.platform.Storage
import io.traffical.core.internal.json.JsonReader
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/** Runs [block] against clients whose surroundings are all fake, on virtual time. */
internal fun clientTest(block: suspend TestEnvironment.() -> Unit) =
    runTest {
        val environment = TestEnvironment(this)
        try {
            environment.block()
        } finally {
            environment.close()
        }
    }

/** A device with one app on it. Creating a second client is what a restart of the app looks like. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class TestEnvironment(
    val scope: TestScope,
) {
    val directory: File = createTempDirectory()
    val server = FakeServer()
    val lifecycle = FakeLifecycle()
    val network = FakeNetwork()
    val logs = CopyOnWriteArrayList<String>()
    val errors = CopyOnWriteArrayList<String>()
    var deviceInfo: Map<String, Any?> = emptyMap()

    /** Instead of [directory]. */
    var storage: Storage? = null

    /** Moves the wall clock without letting time pass, as a user can. */
    var wallClockOffsetMs = 0L

    private val clients = ArrayList<TrafficalClient>()

    val clock =
        object : Clock {
            override fun nowMs(): Long = START_MS + wallClockOffsetMs + scope.testScheduler.currentTime

            override fun elapsedMs(): Long = 5_000 + scope.testScheduler.currentTime
        }

    fun platform(processSuffix: String = ""): Platform =
        Platform(
            transport = server,
            clock = clock,
            lifecycle = lifecycle,
            network = network,
            deviceInfo = { deviceInfo },
            logger = { level, message, _ -> logs += "$level $message" },
            dispatcher = StandardTestDispatcher(scope.testScheduler),
            mainExecutor = { it.run() },
            storage =
                storage ?: object : Storage {
                    override fun backedUpDirectory() = File(directory, "files")

                    override fun privateDirectory() = File(directory, "no_backup")

                    override fun processSuffix() = processSuffix
                },
        )

    fun client(
        env: String = "production",
        processSuffix: String = "",
        configure: TrafficalClientOptions.Builder.() -> Unit = {},
    ): TrafficalClient {
        val options =
            TrafficalClientOptions("org_test", "proj_test", env, "traffical_pk_test") {
                onError = ErrorListener { tag, error -> errors += "$tag: ${error.message}" }
                configure()
            }
        return TrafficalClient(options, platform(processSuffix)).also { clients += it }
    }

    suspend fun startedClient(configure: TrafficalClientOptions.Builder.() -> Unit = {}): TrafficalClient =
        client(configure = configure).also { it.initialize() }

    /** Lets background work run, without any time passing. */
    fun settle() = scope.runCurrent()

    fun passTime(ms: Long) {
        scope.advanceTimeBy(ms)
        scope.runCurrent()
    }

    fun closeAll() {
        clients.forEach { it.close() }
        clients.clear()
        passTime(60_000)
    }

    fun close() {
        closeAll()
        directory.deleteRecursively()
    }

    fun file(name: String): File? = directory.walkTopDown().firstOrNull { it.isFile && it.name == name }

    /** Every request for events that was sent, by the names of the tracked events in it. */
    fun sentBatches(): List<List<Any?>> = server.eventRequests.map { request -> FakeServer.eventsIn(request).map { it["event"] } }

    private companion object {
        /** 2026-01-01. */
        const val START_MS = 1_767_225_600_000L

        fun createTempDirectory(): File =
            File.createTempFile("traffical", "").also {
                it.delete()
                it.mkdirs()
            }
    }
}

/** The Traffical backend, as far as the SDK sees it. */
internal class FakeServer : HttpTransport {
    /** `null` answers 404. */
    var config: String? = TestBundle.json()

    /** The network is down. */
    var isOffline = false
    var latencyMs = 0L

    /** Answers instead of the default behaviour, unless it returns `null`. */
    var onConfig: suspend (HttpRequest) -> HttpResponse? = { null }
    var onEvents: suspend (HttpRequest) -> HttpResponse? = { null }

    val configRequests = CopyOnWriteArrayList<HttpRequest>()
    val eventRequests = CopyOnWriteArrayList<HttpRequest>()

    /** Events in the requests that were answered with a 2xx. */
    val events = CopyOnWriteArrayList<Map<String, Any?>>()

    fun events(type: String): List<Map<String, Any?>> = events.filter { it["type"] == type }

    override suspend fun execute(request: HttpRequest): HttpResponse {
        val isEvents = request.url.endsWith("/v1/events/batch")
        (if (isEvents) eventRequests else configRequests) += request
        delay(latencyMs)
        if (isOffline) throw IOException("no network")
        return if (isEvents) answerEvents(request) else answerConfig(request)
    }

    private suspend fun answerConfig(request: HttpRequest): HttpResponse {
        onConfig(request)?.let { return it }
        val body = config ?: return response(404)
        val etag = "W/\"${body.hashCode()}\""
        return if (request.headers["If-None-Match"] == etag) response(304) else response(200, body, mapOf("etag" to etag))
    }

    private suspend fun answerEvents(request: HttpRequest): HttpResponse {
        val answer = onEvents(request) ?: response(200, """{"accepted":1}""")
        if (answer.isSuccessful) events += eventsIn(request)
        return answer
    }

    companion object {
        fun response(
            status: Int,
            body: String = "",
            headers: Map<String, String> = emptyMap(),
        ) = HttpResponse(status, body.toByteArray(), headers)

        @Suppress("UNCHECKED_CAST")
        fun eventsIn(request: HttpRequest): List<Map<String, Any?>> =
            (JsonReader.parse(request.body!!.decodeToString()) as Map<String, Any?>)["events"] as List<Map<String, Any?>>
    }
}

internal class FakeLifecycle : LifecycleProvider {
    override var isInForeground = true
        private set

    private var listeners = CopyOnWriteArrayList<LifecycleProvider.Listener>()

    val hasListener get() = listeners.isNotEmpty()

    /** Supports several clients at once, unlike a real provider, which belongs to one. */
    override fun setListener(listener: LifecycleProvider.Listener?) {
        if (listener == null) listeners.clear() else listeners += listener
    }

    fun toForeground() {
        isInForeground = true
        listeners.forEach { it.onForeground() }
    }

    fun toBackground() {
        isInForeground = false
        listeners.forEach { it.onBackground() }
    }
}

internal class FakeNetwork : NetworkMonitor {
    private var listener: (() -> Unit)? = null
    val hasListener get() = listener != null

    override fun start(onAvailable: () -> Unit) {
        listener = onAvailable
    }

    override fun stop() {
        listener = null
    }

    fun becomeAvailable() = listener?.invoke()
}
