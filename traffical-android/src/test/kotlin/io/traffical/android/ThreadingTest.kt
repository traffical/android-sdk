package io.traffical.android

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import io.traffical.android.internal.HttpRequest
import io.traffical.android.internal.HttpResponse
import io.traffical.android.internal.HttpTransport
import io.traffical.android.internal.platform.Platform
import io.traffical.android.internal.platform.androidPlatform
import io.traffical.core.internal.json.JsonReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** With real threads and real time. The other tests run in virtual time, on one thread. */
@RunWith(RobolectricTestRunner::class)
class ThreadingTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val configRequests = AtomicInteger()
    private val eventIds = ConcurrentHashMap<String, Int>()
    private val trackedEvents = AtomicInteger()

    private val server =
        object : HttpTransport {
            override suspend fun execute(request: HttpRequest): HttpResponse {
                if (request.body == null) {
                    val number = configRequests.incrementAndGet()
                    val config = TestBundle.json(version = "v$number", treatmentLabel = "label-$number")
                    return HttpResponse(200, config.toByteArray(), mapOf("ETag" to "\"$number\""))
                }
                val body = JsonReader.parse(request.body.decodeToString()) as Map<*, *>
                for (event in body["events"] as List<*>) {
                    event as Map<*, *>
                    eventIds.merge(event["id"] as String, 1, Int::plus)
                    if (event["type"] == "track") trackedEvents.incrementAndGet()
                }
                return HttpResponse(200, "{}".toByteArray(), emptyMap())
            }
        }

    private fun client(
        project: String,
        configure: TrafficalClientOptions.Builder.() -> Unit = {},
    ): TrafficalClient {
        val android = androidPlatform(application)
        val platform =
            Platform(
                transport = server,
                clock = android.clock,
                lifecycle = android.lifecycle,
                network = android.network,
                deviceInfo = android.deviceInfo,
                logger = android.logger,
                dispatcher = android.dispatcher,
                mainExecutor = android.mainExecutor,
                storage = android.storage,
            )
        return TrafficalClient(TrafficalClientOptions("org_test", project, "production", "traffical_pk_test", configure), platform)
    }

    @Test
    fun `calls from many threads at once neither fail nor lose events`() {
        val errors = CopyOnWriteArrayList<Throwable>()
        val client =
            client("proj_threads") {
                onError = ErrorListener { _, error -> errors += error }
                batchSize = 50
            }
        val start = CountDownLatch(1)
        val threads =
            List(THREADS) { index ->
                thread(uncaught = errors) {
                    val random = Random(index.toLong())
                    start.await()
                    repeat(CALLS) { call ->
                        if (call % 5 == 0) client.track("click", mapOf("n" to call))
                        when (random.nextInt(12)) {
                            0 -> client.identify("user-${random.nextInt(5)}")
                            1 -> client.reset()
                            2 -> client.setContext(mapOf("country" to random.nextInt(3)))
                            3 -> client.updateContext(mapOf("plan" to "pro"))
                            4 -> client.trackExposure(client.decide(mapOf("checkout.label" to "d")))
                            5 -> client.applyOverrides(mapOf("home.ratio" to random.nextInt(3)))
                            6 -> client.clearOverrides()
                            7 -> client.refreshConfigAsync()
                            8 -> client.flushEventsAsync()
                            9 -> client.addStateListener(StateListener { }).close()
                            else -> {
                                val label = client.getString("checkout.label", "default")
                                assertTrue(label, label == "default" || label == "Buy" || label.startsWith("label-"))
                            }
                        }
                    }
                }
            }
        start.countDown()
        threads.forEach { it.join(60_000) }
        assertTrue(threads.none { it.isAlive })
        runBlocking { client.closeAndFlush(20_000) }

        assertEquals(emptyList<Throwable>(), errors)
        // The queue is bounded, so a slow machine may drop some. They must be counted then.
        val dropped = client.getDiagnostics().droppedEvents
        assertTrue("$trackedEvents tracked, $dropped dropped", trackedEvents.get() + dropped >= THREADS * CALLS / 5)
        assertEquals("sent twice", emptySet<String>(), eventIds.filterValues { it > 1 }.keys)
        assertTrue(configRequests.get() < THREADS * CALLS / 12)
    }

    @Test
    fun `changes from many threads at once all take effect`() {
        val errors = CopyOnWriteArrayList<Throwable>()
        val client = client("proj_changes")
        val start = CountDownLatch(1)
        val threads =
            List(THREADS) { index ->
                thread(errors) {
                    start.await()
                    repeat(CALLS) { client.applyOverrides(mapOf("$index-$it" to true)) }
                }
            }
        start.countDown()
        threads.forEach { it.join(60_000) }
        assertEquals(emptyList<Throwable>(), errors)
        assertEquals(THREADS * CALLS, client.getOverrides().size)
        client.close()
    }

    @Test
    fun `the stored config never replaces a newer one, whichever arrives first`() {
        repeat(150) { round ->
            val project = "proj_race_$round"
            runBlocking {
                val first = client(project)
                first.initialize()
                first.closeAndFlush()
                val version = "v${configRequests.get() + 1}"
                val second = client(project)
                val versions = CopyOnWriteArrayList<String?>()
                second.addStateListener({ versions += it.configVersion }, Runnable::run)
                second.initialize()
                assertEquals(version, second.configVersion.value)
                second.closeAndFlush()
                assertEquals(version, second.configVersion.value)
                assertTrue("$versions", versions.dropWhile { it != version }.all { it == version })
            }
        }
    }

    @Test
    fun `closing while everything is busy neither fails nor hangs`() {
        repeat(100) { round ->
            val errors = CopyOnWriteArrayList<Throwable>()
            val client = client("proj_close_$round") { onError = ErrorListener { _, error -> errors += error } }
            val ready = CountDownLatch(2)
            val threads =
                List(4) { index ->
                    thread(uncaught = errors) {
                        if (index == 0) {
                            ready.await(1, TimeUnit.SECONDS)
                            client.close()
                        } else {
                            repeat(50) {
                                client.initializeAsync()
                                client.track("click")
                                client.getString("checkout.label", "")
                                if (it == 5) ready.countDown()
                            }
                        }
                    }
                }
            threads.forEach { it.join(20_000) }
            assertTrue(threads.none { it.isAlive })
            runBlocking { client.closeAndFlush(5_000) }
            assertEquals(emptyList<Throwable>(), errors)
        }
    }

    private fun thread(
        uncaught: MutableList<Throwable>,
        block: () -> Unit,
    ) = thread {
        try {
            block()
        } catch (e: Throwable) {
            uncaught += e
        }
    }

    private companion object {
        const val THREADS = 8
        const val CALLS = 500
    }

    @Test
    fun `a slow callback of the app holds up neither the client nor other callers`() {
        val release = CountDownLatch(1)
        val client = client("proj_slow") { onError = ErrorListener { _, _ -> release.await(30, TimeUnit.SECONDS) } }
        client.track("")
        val answers = CountDownLatch(2)
        client.addStateListener({ if (it.hasConfig) answers.countDown() }, Runnable::run)
        client.waitForReadyAsync(5_000, { if (it) answers.countDown() }, Runnable::run)
        val hasAnswers = answers.await(10, TimeUnit.SECONDS)
        release.countDown()
        client.close()
        assertTrue(hasAnswers)
    }

    @Test
    fun `a slow device info provider does not hold up the start, and counts once it is done`() {
        val release = CountDownLatch(1)
        runBlocking {
            client("proj_device").run {
                initialize()
                closeAndFlush()
            }
            val client =
                client("proj_device") {
                    deviceInfoProvider =
                        DeviceInfoProvider {
                            release.await(30, TimeUnit.SECONDS)
                            mapOf("plan" to "pro")
                        }
                }
            assertTrue(client.waitForReady(10_000))
            assertEquals(false, client.getBoolean("search.enabled", false))
            release.countDown()
            withTimeout(10_000) { while (!client.getBoolean("search.enabled", false)) delay(10) }
            client.close()
        }
    }

    @Test
    fun `a slow collector of the state does not block the caller of another function`() {
        val client = client("proj_collector")
        val isCollecting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val collector =
            CoroutineScope(Dispatchers.Unconfined).launch {
                client.state.collect {
                    if (!it.hasConfig) return@collect
                    isCollecting.countDown()
                    release.await(30, TimeUnit.SECONDS)
                }
            }
        client.initializeAsync()
        assertTrue(isCollecting.await(10, TimeUnit.SECONDS))
        val hasReturned = CountDownLatch(1)
        thread {
            client.identify("user")
            client.getString("checkout.label", "")
            hasReturned.countDown()
        }
        val result = hasReturned.await(5, TimeUnit.SECONDS)
        release.countDown()
        collector.cancel()
        client.close()
        assertTrue(result)
    }
}
