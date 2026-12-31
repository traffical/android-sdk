package io.traffical.devicetests

import android.content.Context
import android.os.StrictMode
import io.traffical.android.ConfigSource
import io.traffical.android.ErrorListener
import io.traffical.android.LogLevel
import io.traffical.android.TrafficalClient
import io.traffical.android.TrafficalClientOptions
import io.traffical.android.TrafficalState
import io.traffical.core.DecisionResult
import io.traffical.spec.EventSpec
import io.traffical.spec.HostileSpec
import io.traffical.spec.ParitySpec
import io.traffical.spec.ResolutionSpec
import io.traffical.spec.SpecCase
import io.traffical.spec.SpecRequest
import io.traffical.spec.SpecSubject
import io.traffical.spec.asObject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList

/** Each suite returns what went wrong. */
internal class DeviceSuites(
    private val context: Context,
) {
    private val problems = ArrayList<String>()

    fun run(name: String): List<String> {
        when (name) {
            "vectors" -> vectors()
            "parity" -> parity()
            "delivery" -> delivery()
            "before-kill" -> beforeKill()
            "after-kill" -> afterKill()
            "main-thread" -> mainThread()
            "production" -> production()
            else -> problems += "no such suite"
        }
        return problems
    }

    private fun check(
        what: String,
        expected: Any?,
        actual: Any?,
    ) {
        if (expected != actual) problems += "$what: expected <$expected> but was <$actual>"
    }

    /** The vectors of sdk-spec, through the public client. */
    private fun vectors() {
        val client =
            object : SpecSubject {
                override fun decide(request: SpecRequest): DecisionResult {
                    request.reasonToSkipForClients()?.let { throw SkippedException(it) }
                    return checkNotNull(decideWith(request.bundleJson, request.context, request.defaults)) { "the config was rejected" }
                }
            }
        val resolution = ResolutionSpec(client).cases()
        val hostile = HostileSpec.bundleCases { decideWith(it, HostileSpec.context, HostileSpec.defaults) }
        val count = runCases(resolution) + runCases(hostile)
        if (count < MIN_VECTORS) problems += "only $count vectors"
    }

    /** Returns how many it ran. */
    private fun runCases(cases: List<SpecCase>): Int =
        cases.count { case ->
            try {
                case.run()
                true
            } catch (_: SkippedException) {
                false
            } catch (e: Throwable) {
                problems += "$case: $e"
                true
            }
        }

    private class SkippedException(
        reason: String,
    ) : Exception(reason)

    private fun decideWith(
        bundle: String,
        context: Map<String, Any?>,
        defaults: Map<String, Any?>,
    ): DecisionResult? =
        client("vectors", NO_SERVER) {
            localConfig = bundle
            disableCloudEvents = true
        }.use { client ->
            if (runBlocking { client.waitForReady(TIMEOUT_MS) }) client.decide(context, defaults) else null
        }

    /** What the JavaScript SDK answered. Regular expressions, number formats and `exp` differ between runtimes. */
    private fun parity() {
        ParitySpec.checkDecisions(ParitySpec.decisions())
        val patterns = ParitySpec.patternBundle(ParitySpec.patterns())
        val result = checkNotNull(decideWith(patterns.json, patterns.context + ("userId" to "u"), patterns.expected.mapValues { null }))
        for ((key, value) in patterns.expected) check(key, value, result.assignments[key])
    }

    /** Fetch, refresh, exposure and tracking, over a real connection. */
    private fun delivery() =
        TestServer(CONFIG).use { server ->
            val errors = CopyOnWriteArrayList<String>()
            client("delivery", server.url) { onError = ErrorListener { tag, error -> errors += "$tag: $error" } }.use { client ->
                runBlocking {
                    client.initialize()
                    check("source", ConfigSource.NETWORK, client.state.value.source)
                    check("refresh", true, client.refreshConfig())
                    check("requests", listOf(null, "W/\"1\""), server.requests.map { it.headers["if-none-match"] })
                    client.identify("user-2")
                    check("value", "Get it now", client.getString("checkout.label", "Buy"))
                    client.track("purchase", mapOf("value" to 9.99))
                    server.failures = 1
                    client.flushEvents()
                    check("events", 0, server.events.size)
                    client.flushEvents()
                }
                check("event types", listOf("decision", "exposure", "track"), server.events.map { it["type"] })
                check("unit", setOf("user-2"), server.events.map { it["unitKey"] }.toSet())
                for (event in server.events) EventSpec.assertValid(event.asObject())
            }
            check("errors", 1, errors.size)
        }

    /** The script kills the process after this. */
    private fun beforeKill() {
        // On purpose without closing it.
        val client =
            TestServer(CONFIG, KILL_PORT).use { server ->
                client("kill", server.url).also { runBlocking { it.initialize() } }
            }
        client.identify("user-2")
        client.track("first")
        client.track("second")
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (client.getDiagnostics().queuedEvents < 2 && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
        check("queued", 2, client.getDiagnostics().queuedEvents)
        context
            .getSharedPreferences("kill", 0)
            .edit()
            .putString("stable-id", client.getStableId())
            .commit()
    }

    private fun afterKill() {
        // The data belongs to the URL, so this has to be the same one. There is no server yet.
        val offline = client("kill", "http://127.0.0.1:$KILL_PORT")
        runBlocking { withTimeout(TIMEOUT_MS) { offline.state.first { it.hasConfig } } }
        check("source", ConfigSource.CACHE, offline.state.value.source)
        check("anonymous ID", context.getSharedPreferences("kill", 0).getString("stable-id", ""), offline.getStableId())
        // Still the user of the last run.
        check("value", "Get it now", offline.getString("checkout.label", "Buy"))
        runBlocking { offline.closeAndFlush() }
        TestServer(CONFIG, KILL_PORT).use { server ->
            client("kill", server.url).use { runBlocking { it.flushEvents() } }
            val tracked = server.events.filter { it["type"] == "track" }
            check("events", listOf("first", "second"), tracked.map { it["event"] })
            check("units", listOf("user-2", "user-2"), tracked.map { it["unitKey"] })
        }
    }

    /** Must run on the main thread. A disk or network access there throws. */
    private fun mainThread() =
        TestServer(CONFIG).use { server ->
            val policy = StrictMode.getThreadPolicy()
            // Without any other penalty: with one, the system waits until this function has returned.
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy
                    .Builder()
                    .detectAll()
                    .penaltyDeath()
                    .build(),
            )
            val client = client("main-thread", server.url) { localConfig = CONFIG }
            client.identify("user-2")
            client.initializeAsync()
            repeat(READS) {
                client.getString("checkout.label", "Buy")
                client.decide(mapOf("n" to it), mapOf("checkout.label" to "Buy"))
                client.track("click")
            }
            client.flushEventsAsync()
            client.refreshConfigAsync()
            client.reset()
            client.close()
            StrictMode.setThreadPolicy(policy)
            // The client contains errors, those of StrictMode included.
            check("error", null, client.getDiagnostics().lastError)
        }

    /** Whether the device trusts the certificate of the real server. The key is not valid, so the answer is 401. */
    private fun production() {
        val errors = CopyOnWriteArrayList<Throwable>()
        client("production", TrafficalClientOptions.DEFAULT_BASE_URL) { onError = ErrorListener { _, error -> errors += error } }.use {
            runBlocking { it.initialize() }
            check("status", TrafficalState.Status.ERROR, it.state.value.status)
        }
        Thread.sleep(POLL_MS)
        if (errors.none { it.message.orEmpty().startsWith("HTTP 401") }) problems += "not refused with a 401: $errors"
    }

    private fun client(
        project: String,
        url: String,
        configure: TrafficalClientOptions.Builder.() -> Unit = {},
    ) = TrafficalClient(
        context,
        TrafficalClientOptions("org_test", project, "test", "traffical_pk_test") {
            baseUrl = url
            logLevel = LogLevel.NONE
            configure()
        },
    )

    private companion object {
        const val NO_SERVER = "http://127.0.0.1:1"
        const val KILL_PORT = 18_917
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 100L
        const val READS = 500
        const val MIN_VECTORS = 60

        const val CONFIG =
            """{"version": "1", "orgId": "org_test", "projectId": "test", "env": "test",
            "hashing": {"unitKey": "userId", "bucketCount": 1000},
            "parameters": [{"key": "checkout.label", "type": "string", "default": "Buy", "layerId": "layer_checkout"}],
            "layers": [{"id": "layer_checkout", "policies": [{
              "id": "pol_label", "state": "running", "kind": "static", "conditions": [],
              "allocations": [
                {"name": "control", "bucketRange": [0, 499], "overrides": {}},
                {"name": "treatment", "bucketRange": [500, 999], "overrides": {"checkout.label": "Get it now"}}]}]}]}"""
    }
}
