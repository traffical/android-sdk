package io.traffical.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ConfigTest {
    @Test
    fun `the constructor does not touch the network`() =
        clientTest {
            client().getString("checkout.label", "")
            passTime(3_600_000)
            assertEquals(0, server.configRequests.size)
            assertEquals(1, logs.count { "initialize()" in it })
        }

    @Test
    fun `sends what the backend expects`() =
        clientTest {
            client(env = "pre prod/1").initialize()
            val request = server.configRequests.single()
            assertEquals("https://sdk.traffical.io/v1/config/proj_test?env=pre%20prod%2F1", request.url)
            assertEquals("Bearer traffical_pk_test", request.headers["Authorization"])
            assertEquals("android", request.headers["X-SDK-Name"])
            assertNotNull(request.headers["X-SDK-Version"])
            assertNull(request.headers["If-None-Match"])
        }

    @Test
    fun `goes from not ready to ready`() =
        clientTest {
            val client = client()
            assertEquals(TrafficalState.Status.NOT_READY, client.state.value.status)
            client.initialize()
            assertEquals(TrafficalState(TrafficalState.Status.READY, ConfigSource.NETWORK, TestBundle.VERSION), client.state.value)
            assertEquals(TestBundle.VERSION, client.configVersion.value)
        }

    @Test
    fun `without network, a first start reports an error and recovers`() =
        clientTest {
            server.isOffline = true
            val client = client()
            assertFalse(client.waitForReady())
            assertEquals(TrafficalState.Status.ERROR, client.state.value.status)
            server.isOffline = false
            network.becomeAvailable()
            passTime(5_000)
            assertEquals(TrafficalState.Status.READY, client.state.value.status)
        }

    @Test
    fun `waitForReady returns with the cached config, and the network replaces it`() =
        clientTest {
            client().run {
                initialize()
                closeAndFlush()
            }
            server.latencyMs = 3_000
            server.config = TestBundle.json(version = "2")
            val client = client()
            val before = clock.elapsedMs()
            assertTrue(client.waitForReady())
            assertEquals(before, clock.elapsedMs())
            assertEquals(ConfigSource.CACHE, client.state.value.source)
            passTime(3_000)
            assertEquals(TrafficalState(TrafficalState.Status.READY, ConfigSource.NETWORK, "2"), client.state.value)
        }

    @Test
    fun `waitForReady gives up after the timeout`() =
        clientTest {
            server.latencyMs = 8_000
            val client = client()
            val before = clock.elapsedMs()
            assertFalse(client.waitForReady(1_000))
            assertEquals(1_000, clock.elapsedMs() - before)
            assertTrue(client.waitForReady(10_000))
        }

    @Test
    fun `a config from the last run counts as stale while the network is down`() =
        clientTest {
            client().run {
                initialize()
                closeAndFlush()
            }
            server.isOffline = true
            val client = client()
            client.initialize()
            assertEquals(TrafficalState.Status.STALE, client.state.value.status)
            assertEquals("Buy", client.getString("checkout.label", "", mapOf("userId" to TestBundle.USER_IN_CONTROL)))
        }

    @Test
    fun `the cached config wins over the one shipped with the app`() =
        clientTest {
            client().run {
                initialize()
                closeAndFlush()
            }
            val client = client { localConfig = TestBundle.json(version = "shipped") }
            settle()
            assertEquals(TestBundle.VERSION, client.configVersion.value)
            val fresh = client(env = "staging") { localConfig = TestBundle.json(version = "shipped") }
            settle()
            assertEquals("shipped", fresh.configVersion.value)
            assertEquals(ConfigSource.LOCAL, fresh.state.value.source)
        }

    @Test
    fun `an unchanged config is not fetched twice, across restarts too`() =
        clientTest {
            val first = client()
            first.initialize()
            val decision = first.decide(mapOf("checkout.label" to ""))
            assertTrue(first.refreshConfig())
            assertNotNull(server.configRequests.last().headers["If-None-Match"])
            assertEquals(decision.decisionId, first.decide(mapOf("checkout.label" to "")).decisionId)
            first.closeAndFlush()
            val second = client()
            second.initialize()
            assertEquals(server.configRequests[1].headers["If-None-Match"], server.configRequests.last().headers["If-None-Match"])
            assertEquals(ConfigSource.CACHE, second.state.value.source)
            assertEquals(TrafficalState.Status.READY, second.state.value.status)
        }

    @Test
    fun `the same config with another etag keeps the decisions`() =
        clientTest {
            var requests = 0
            server.onConfig = { FakeServer.response(200, TestBundle.json(), mapOf("ETag" to "\"${requests++}\"")) }
            val client = client()
            client.initialize()
            val decision = client.decide(mapOf("checkout.label" to ""))
            client.refreshConfig()
            assertEquals(decision.decisionId, client.decide(mapOf("checkout.label" to "")).decisionId)
        }

    @Test
    fun `a config that is not valid is ignored, on disk as well`() =
        clientTest {
            val client = client()
            client.initialize()
            server.config = """{"version": "bad", "layers": 1}"""
            assertFalse(client.refreshConfig())
            assertEquals(TrafficalState(TrafficalState.Status.STALE, ConfigSource.NETWORK, TestBundle.VERSION), client.state.value)
            assertEquals(1, client.getDiagnostics().rejectedBundles)
            client.closeAndFlush()
            val next = client()
            settle()
            assertEquals(TestBundle.VERSION, next.configVersion.value)
        }

    @Test
    fun `a damaged cache is deleted`() =
        clientTest {
            client().run {
                initialize()
                closeAndFlush()
            }
            val file = file("config")!!
            for (content in listOf(file.readText().dropLast(5), "", "garbage", "{}\n{}", file.readText().replace("Buy", "Bye!"))) {
                file.writeText(content)
                val client = client()
                settle()
                assertEquals(TrafficalState.Status.NOT_READY, client.state.value.status)
                assertFalse(file.exists())
                client.closeAndFlush()
            }
        }

    @Test
    fun `refreshes at the interval, only in the foreground`() =
        clientTest {
            client().initialize()
            passTime(600_000)
            val requests = server.configRequests.size
            assertTrue("$requests", requests in 10..12)
            lifecycle.toBackground()
            passTime(600_000)
            assertEquals(requests, server.configRequests.size)
            lifecycle.toForeground()
            settle()
            assertEquals(requests + 1, server.configRequests.size)
        }

    @Test
    fun `a short visit to the background does not cause a refresh`() =
        clientTest {
            client().initialize()
            lifecycle.toBackground()
            passTime(1_000)
            lifecycle.toForeground()
            settle()
            assertEquals(1, server.configRequests.size)
            passTime(70_000)
            assertEquals(2, server.configRequests.size)
        }

    @Test
    fun `a refresh by the app moves the next one`() =
        clientTest {
            val client = client()
            client.initialize()
            passTime(50_000)
            client.refreshConfig()
            passTime(50_000)
            assertEquals(2, server.configRequests.size)
            passTime(20_000)
            assertEquals(3, server.configRequests.size)
        }

    @Test
    fun `follows the refresh hint of the server`() =
        clientTest {
            server.onConfig = { FakeServer.response(200, TestBundle.json(), mapOf("X-Suggested-Refresh-Ms" to "300000")) }
            client().initialize()
            passTime(260_000)
            assertEquals(1, server.configRequests.size)
            passTime(80_000)
            assertEquals(2, server.configRequests.size)
        }

    @Test
    fun `backs off while the server fails`() =
        clientTest {
            server.onConfig = { FakeServer.response(500) }
            client().initialize()
            passTime(3_600_000)
            assertTrue("${server.configRequests.size}", server.configRequests.size in 15..35)
        }

    @Test
    fun `waits as long as the server asks`() =
        clientTest {
            server.onConfig = { FakeServer.response(503, headers = mapOf("Retry-After" to "120")) }
            client().initialize()
            passTime(119_000)
            assertEquals(1, server.configRequests.size)
            passTime(2_000)
            assertEquals(2, server.configRequests.size)
        }

    @Test
    fun `asks once an hour when the key is refused, or when the app is opened again`() =
        clientTest {
            server.onConfig = { FakeServer.response(401) }
            val client = client()
            client.initialize()
            passTime(3_000_000)
            assertEquals(1, server.configRequests.size)
            lifecycle.toBackground()
            passTime(1_000)
            lifecycle.toForeground()
            settle()
            assertEquals(2, server.configRequests.size)
            passTime(3_000_000)
            assertEquals(2, server.configRequests.size)
            // An app that never leaves the foreground, such as a kiosk.
            passTime(24 * 3_600_000)
            assertTrue("${server.configRequests.size}", server.configRequests.size in 22..30)
            server.onConfig = { null }
            assertTrue(client.refreshConfig())
        }

    @Test
    fun `refreshes at the same time share one request`() =
        clientTest {
            server.latencyMs = 100
            val client = client()
            val results = List(20) { scope.async { client.refreshConfig() } }.map { it.await() }
            assertEquals(List(20) { true }, results)
            assertEquals(1, server.configRequests.size)
        }

    @Test
    fun `cancelling a caller does not cancel the refresh`() =
        clientTest {
            server.latencyMs = 100
            val client = client()
            val caller = scope.launch { client.initialize() }
            passTime(50)
            caller.cancel()
            passTime(100)
            assertEquals(TrafficalState.Status.READY, client.state.value.status)
        }

    @Test
    fun `a refresh right after the start does not overtake the cache`() =
        clientTest {
            client().run {
                initialize()
                closeAndFlush()
            }
            server.config = TestBundle.json(version = "2")
            val client = client()
            assertTrue(client.refreshConfig())
            passTime(1_000)
            assertEquals("2", client.configVersion.value)
        }

    @Test
    fun `closing while a refresh runs ends the wait and not the caller`() =
        clientTest {
            val request = CompletableDeferred<Unit>()
            server.onConfig = {
                request.await()
                null
            }
            val client = client()
            var result: Boolean? = null
            val caller =
                scope.launch {
                    result = client.refreshConfig()
                    delay(1)
                }
            settle()
            client.close()
            passTime(6_000)
            assertEquals(false, result)
            assertTrue(caller.isCompleted && !caller.isCancelled)
            client.initialize()
            assertFalse(client.refreshConfig())
            assertEquals(TrafficalState.Status.CLOSED, client.state.value.status)
        }

    @Test
    fun `a new config changes what is read`() =
        clientTest {
            val client = client()
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)
            assertEquals("Get it now", client.getString("checkout.label", ""))
            server.config = TestBundle.json(version = "2", treatmentLabel = "Grab it")
            passTime(70_000)
            assertEquals("Grab it", client.getString("checkout.label", ""))
        }

    @Test
    fun `state listeners get the current state and every change`() =
        clientTest {
            val client = client()
            val states = ArrayList<TrafficalState.Status>()
            val listening = client.addStateListener({ states += it.status })
            settle()
            client.initialize()
            settle()
            listening.close()
            server.isOffline = true
            client.refreshConfig()
            settle()
            assertEquals(listOf(TrafficalState.Status.NOT_READY, TrafficalState.Status.READY), states)
        }

    @Test
    fun `tells about policies it cannot resolve`() =
        clientTest {
            server.config =
                TestBundle.json().replace(
                    "\"conditions\": [],",
                    "\"conditions\": [], \"entityConfig\": {\"entityKeys\": [\"sku\"], \"resolutionMode\": \"edge\"},",
                )
            client { logLevel = LogLevel.INFO }.initialize()
            assertEquals(1, logs.count { "pol_label" in it })
        }

    @Test
    fun `refreshing goes on once the key works again`() =
        clientTest {
            val client = startedClient()
            server.onConfig = { FakeServer.response(403) }
            passTime(120_000)
            val refused = server.configRequests.size
            passTime(1_800_000)
            assertEquals(refused, server.configRequests.size)
            server.onConfig = { null }
            assertTrue(client.refreshConfig())
            passTime(600_000)
            assertTrue(server.configRequests.size > refused + 5)
        }

    @Test
    fun `a cached config that was changed on disk is not used, valid or not`() =
        clientTest {
            startedClient().closeAndFlush()
            val file = file("config")!!
            file.writeText(file.readText().replace("Get it now", "Get it n0w"))
            server.isOffline = true
            assertFalse(client().waitForReady())
            assertNull(file("config"))
            server.isOffline = false
            val client = startedClient()
            assertEquals("Get it now", client.getString("checkout.label", "", mapOf("userId" to TestBundle.USER_IN_TREATMENT)))
        }

    @Test
    fun `a cached config that cannot be read is not deleted`() =
        clientTest {
            startedClient().closeAndFlush()
            val file = file("config")!!
            file.delete()
            file.mkdirs()
            server.isOffline = true
            client().waitForReady()
            assertTrue(file.exists())
        }

    @Test
    fun `follows the refresh hint in the config, across responses without a body`() =
        clientTest {
            server.config = TestBundle.json().replaceFirst("{", "{\"suggestedRefreshMs\": 600000,")
            startedClient()
            passTime(500_000)
            assertEquals(1, server.configRequests.size)
            passTime(200_000)
            assertEquals(2, server.configRequests.size)
            passTime(300_000)
            assertEquals(2, server.configRequests.size)
        }

    @Test
    fun `an etag that cannot be a header is left out`() =
        clientTest {
            server.onConfig = { FakeServer.response(200, server.config!!, mapOf("ETag" to "\"ü\"")) }
            val client = startedClient()
            client.refreshConfig()
            assertEquals(listOf(null, null), server.configRequests.map { it.headers["If-None-Match"] })
        }

    @Test
    fun `an error of the HTTP client stays inside`() =
        clientTest {
            server.onConfig = { throw NoClassDefFoundError("monitoring") }
            server.onEvents = { throw AssertionError("monitoring") }
            val client = startedClient()
            assertFalse(client.refreshConfig())
            client.track("a")
            client.flushEvents()
            server.onConfig = { null }
            server.onEvents = { null }
            passTime(600_000)
            assertTrue(client.state.value.hasConfig)
            assertEquals(1, server.events.size)
        }

    @Test
    fun `state listeners are not called after they are removed`() =
        clientTest {
            val posted = ArrayDeque<Runnable>()
            val states = ArrayList<TrafficalState>()
            val client = client()
            val registration = client.addStateListener({ states += it }, { posted += it })
            client.initialize()
            settle()
            assertTrue(posted.isNotEmpty())
            registration.close()
            posted.forEach { it.run() }
            assertEquals(emptyList<TrafficalState>(), states)
        }

    @Test
    fun `whatever happens, it ends well`() {
        repeat(100) { seed ->
            clientTest {
                val random = Random(seed)
                val client = client()
                repeat(60) {
                    when (random.nextInt(14)) {
                        0 -> lifecycle.toBackground()
                        1 -> lifecycle.toForeground()
                        2 -> network.becomeAvailable()
                        3 -> server.isOffline = random.nextBoolean()
                        4 -> server.latencyMs = random.nextInt(5) * 1_000L
                        5 -> listOf(500, 429, 403, 404, null).random(random).let { status ->
                            server.onConfig =
                                { status?.let(FakeServer::response) }
                        }
                        6 -> listOf(500, 429, 403, 413, null).random(random).let { status ->
                            server.onEvents =
                                { status?.let(FakeServer::response) }
                        }
                        7 -> scope.launch { client.initialize() }.also { if (random.nextBoolean()) it.cancel() }
                        8 -> scope.launch { client.refreshConfig() }
                        9 -> scope.launch { client.flushEvents() }.also { if (random.nextBoolean()) it.cancel() }
                        10 -> client.track("e")
                        else -> passTime(random.nextLong(20_000))
                    }
                }
                server.isOffline = false
                server.latencyMs = 0
                server.onConfig = { null }
                server.onEvents = { null }
                server.config = TestBundle.json(version = "last")
                lifecycle.toBackground()
                lifecycle.toForeground()
                scope.launch { client.initialize() }
                passTime(700_000)
                assertEquals("seed $seed", "last", client.configVersion.value)
                assertEquals("seed $seed", 0, client.getDiagnostics().queuedEvents)
                assertEquals("seed $seed", server.events.size, server.events.distinctBy { it["id"] }.size)
            }
        }
    }

    @Test
    fun `a config that could not be stored is stored later, although it stays the same`() =
        clientTest {
            // A device that nobody has unlocked yet.
            directory.deleteRecursively()
            directory.writeText("")
            val client = startedClient()
            passTime(200_000)
            assertEquals(TestBundle.VERSION, client.configVersion.value)
            directory.delete()
            passTime(200_000)
            assertNotNull(file("config"))
            assertTrue(
                server.configRequests
                    .last()
                    .headers
                    .containsKey("If-None-Match"),
            )
        }

    @Test
    fun `a client that is closed once it is ready leaves a config for the next start`() =
        clientTest {
            server.latencyMs = 100
            val client = client()
            assertTrue(client.waitForReady())
            client.close()
            passTime(10_000)
            server.isOffline = true
            assertTrue(client().waitForReady())
        }
}
