package io.traffical.android

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.SocketTimeoutException
import kotlin.random.Random

class DeliveryTest {
    private fun eventNamesIn(file: File): List<String> =
        Regex("\"event\":\"([^\"]*)\"").findAll(file.readText()).map { it.groupValues[1] }.toList()

    @Test
    fun `sends a batch when it is full, and the rest after the interval`() =
        clientTest {
            val client = startedClient()
            repeat(10) { client.track("e$it") }
            settle()
            assertEquals(10, server.events.size)
            client.track("late")
            passTime(29_000)
            assertEquals(10, server.events.size)
            passTime(1_000)
            assertEquals(11, server.events.size)
            assertEquals(2, server.eventRequests.size)
        }

    @Test
    fun `sends when the app goes to the background`() =
        clientTest {
            startedClient().track("e")
            lifecycle.toBackground()
            settle()
            assertEquals(1, server.events.size)
        }

    @Test
    fun `events survive the end of the process`() =
        clientTest {
            server.isOffline = true
            val client = client()
            client.track("a")
            client.track("b", mapOf("text" to "line\nbreak \u2028 ü"))
            settle()
            // Nothing is closed or flushed here: this is what a killed process leaves behind.
            val left = file("events.jsonl")!!.readText()
            client.closeAndFlush()
            server.isOffline = false
            assertEquals(2, left.lines().count { it.isNotEmpty() })
            file("events.jsonl")!!.writeText(left)

            val next = client()
            next.track("c")
            next.flushEvents()
            assertEquals(listOf("a", "b", "c"), server.events.map { it["event"] })
            assertEquals("line\nbreak \u2028 ü", (server.events[1]["properties"] as Map<*, *>)["text"])
            assertNull(file("events.jsonl"))
        }

    @Test
    fun `an event that was cut off is dropped, and does not harm the next one`() =
        clientTest {
            server.isOffline = true
            client().run {
                track("a")
                closeAndFlush()
            }
            val file = file("events.jsonl")!!
            file.appendText(file.readText().dropLast(20))
            val client = client()
            client.track("b")
            settle()
            client.closeAndFlush()
            server.isOffline = false
            client().flushEvents()
            assertEquals(listOf("a", "b"), server.events.map { it["event"] })
        }

    @Test
    fun `events older than a week are dropped`() =
        clientTest {
            server.isOffline = true
            client().run {
                track("a")
                closeAndFlush()
            }
            server.isOffline = false
            wallClockOffsetMs = 7 * 86_400_000L
            val client = client()
            client.flushEvents()
            assertEquals(0, server.eventRequests.count { it.body!!.isEmpty() } + server.events.size)
            assertEquals(1, client.getDiagnostics().droppedEvents)
        }

    @Test
    fun `resends when the network returns`() =
        clientTest {
            server.isOffline = true
            val client = startedClient()
            client.track("a")
            passTime(200_000)
            server.isOffline = false
            network.becomeAvailable()
            passTime(5_000)
            assertEquals(1, server.events.size)
        }

    @Test
    fun `backs off while the server fails, and keeps the events`() =
        clientTest {
            server.onEvents = { FakeServer.response(503) }
            val client = startedClient()
            repeat(10) { client.track("a") }
            passTime(3_600_000)
            repeat(50) { client.track("b") }
            settle()
            val requests = server.eventRequests.size
            assertTrue("$requests", requests in 15..35)
            assertEquals(60, client.getDiagnostics().queuedEvents)
            server.onEvents = { null }
            client.flushEvents()
            assertEquals(60, server.events.size)
        }

    @Test
    fun `stops sending when the key is refused, and tries again on the next start`() =
        clientTest {
            server.onEvents = { FakeServer.response(401) }
            val client = startedClient()
            client.track("a")
            passTime(3_600_000)
            client.track("b")
            client.flushEvents()
            assertEquals(1, server.eventRequests.size)
            // The specification wants no more events to be collected then.
            assertEquals(1, client.getDiagnostics().queuedEvents)
            assertEquals(1, client.getDiagnostics().droppedEvents)
            client.closeAndFlush()
            server.onEvents = { null }
            client().flushEvents()
            assertEquals(listOf("a"), server.events.map { it["event"] })
        }

    @Test
    fun `drops what the server does not take`() =
        clientTest {
            server.onEvents = { FakeServer.response(400) }
            val client = client()
            client.track("a")
            client.flushEvents()
            server.onEvents = { FakeServer.response(200, """{"accepted":1,"validationErrors":[{"index":0,"error":"no good"}]}""") }
            repeat(2) { client.track("b") }
            client.flushEvents()
            assertEquals(2, client.getDiagnostics().droppedEvents)
            assertEquals(0, client.getDiagnostics().queuedEvents)
            assertEquals(1, logs.count { "no good" in it })
        }

    @Test
    fun `makes requests smaller if the server asks for that`() =
        clientTest {
            server.onEvents = { if (FakeServer.eventsIn(it).size > 3) FakeServer.response(413) else null }
            val client = client()
            server.isOffline = true
            repeat(20) { client.track("e$it") }
            settle()
            server.isOffline = false
            client.flushEvents()
            assertEquals(List(20) { "e$it" }, server.events.map { it["event"] })
        }

    @Test
    fun `sends at most 100 events at once`() =
        clientTest {
            server.isOffline = true
            val client = client()
            repeat(250) { client.track("e") }
            settle()
            server.isOffline = false
            server.eventRequests.clear()
            client.flushEvents()
            assertEquals(listOf(100, 100, 50), server.eventRequests.map { FakeServer.eventsIn(it).size })
        }

    @Test
    fun `keeps the newest 1000 events, on disk as well`() =
        clientTest {
            server.isOffline = true
            val client = client()
            repeat(5) {
                repeat(500) { client.track("e") }
                settle()
            }
            client.track("last")
            settle()
            assertEquals(1_000, client.getDiagnostics().queuedEvents)
            assertEquals(1_501, client.getDiagnostics().droppedEvents)
            client.closeAndFlush()
            assertEquals(1_000, file("events.jsonl")!!.readLines().size)
            server.isOffline = false
            client().flushEvents()
            assertEquals(1_000, server.events.size)
            assertEquals("last", server.events.last()["event"])
        }

    @Test
    fun `an event that is far too large is dropped`() =
        clientTest {
            val client = client()
            client.track("big", mapOf("text" to "x".repeat(70_000)))
            client.track("small")
            client.flushEvents()
            assertEquals(listOf("small"), server.events.map { it["event"] })
        }

    @Test
    fun `events tracked while a request runs are sent once`() =
        clientTest {
            val answer = CompletableDeferred<Unit>()
            server.onEvents = {
                answer.await()
                null
            }
            val client = startedClient()
            repeat(10) { client.track("a") }
            settle()
            repeat(15) { client.track("b") }
            settle()
            answer.complete(Unit)
            settle()
            assertEquals(listOf(10, 15), server.eventRequests.map { FakeServer.eventsIn(it).size })
            assertNull(file("events.jsonl"))
        }

    @Test
    fun `two clients for the same project share the file, but not the events`() =
        clientTest {
            server.isOffline = true
            val first = client()
            val second = client()
            first.track("first")
            second.track("second")
            settle()
            assertEquals(2, file("events.jsonl")!!.readLines().size)
            server.isOffline = false
            second.flushEvents()
            assertEquals(listOf("second"), server.events.map { it["event"] })
            assertEquals(1, file("events.jsonl")!!.readLines().size)
            first.flushEvents()
            assertEquals(listOf("second", "first"), server.events.map { it["event"] })
            assertNull(file("events.jsonl"))
        }

    @Test
    fun `a client takes over the events of one that is closed later`() =
        clientTest {
            server.isOffline = true
            val first = client()
            first.track("first")
            settle()
            val second = client()
            second.track("second")
            settle()
            first.closeAndFlush()
            server.isOffline = false
            second.flushEvents()
            assertEquals(listOf("first", "second"), server.events.map { it["event"] })
            assertNull(file("events.jsonl"))
        }

    @Test
    fun `another process has a queue of its own`() =
        clientTest {
            server.isOffline = true
            client().track("main")
            client(processSuffix = "-remote").track("remote")
            settle()
            assertEquals(1, file("events.jsonl")!!.readLines().size)
            assertEquals(1, file("events-remote.jsonl")!!.readLines().size)
        }

    @Test
    fun `close sends what is left, and drops what comes after`() =
        clientTest {
            server.latencyMs = 100
            val client = startedClient()
            client.track("a")
            client.close()
            client.close()
            client.track("b")
            client.getString("checkout.label", "")
            passTime(1_000)
            assertEquals(listOf("a"), server.events.map { it["event"] })
            assertEquals(false, lifecycle.hasListener)
            assertEquals(false, network.hasListener)
        }

    @Test
    fun `close gives up after five seconds, and leaves the events for the next start`() =
        clientTest {
            val client = startedClient()
            server.latencyMs = 60_000
            client.track("a")
            val before = clock.elapsedMs()
            client.closeAndFlush()
            assertEquals(5_000, clock.elapsedMs() - before)
            passTime(120_000)
            assertEquals(0, server.events.size)
            server.latencyMs = 0
            client().flushEvents()
            assertEquals(1, server.events.size)
        }

    @Test
    fun `sends nothing before the client is initialized, unless asked to`() =
        clientTest {
            val client = client()
            repeat(20) { client.track("a") }
            passTime(60_000)
            lifecycle.toBackground()
            passTime(60_000)
            client.close()
            passTime(60_000)
            assertEquals(0, server.eventRequests.size)
            assertEquals(1, logs.count { "initialize() has not been called" in it })
            startedClient()
            passTime(30_000)
            assertEquals(20, server.events.size)
        }

    @Test
    fun `an event tracked right before the client is closed is sent`() =
        clientTest {
            val client = client()
            scope.launch { client.initialize() }
            settle()
            val next = client()
            scope.launch { next.initialize() }
            next.track("a")
            next.close()
            passTime(10_000)
            client.track("b")
            client.close()
            passTime(10_000)
            assertEquals(listOf("a", "b"), server.events.map { it["event"] })
        }

    @Test
    fun `an event that waits for the config survives closing the client`() =
        clientTest {
            val client = client()
            client.setContext(mapOf("plan" to "pro"))
            client.track("a")
            client.close()
            passTime(10_000)
            assertEquals(0, client.getDiagnostics().droppedEvents)
            startedClient().flushEvents()
            assertEquals(listOf("a"), server.events.map { it["event"] })
        }

    @Test
    fun `a full queue gives up decisions before anything else`() =
        clientTest {
            server.isOffline = true
            val client = startedClient { localConfig = TestBundle.json() }
            client.track("purchase")
            repeat(1_500) { client.decide(mapOf("checkout.label" to "$it", "n$it" to it)) }
            settle()
            server.isOffline = false
            client.flushEvents()
            assertEquals(1_000, server.events.size)
            assertEquals(1, server.events("track").size)
        }

    @Test
    fun `a decision that is too large is sent without what makes it large`() =
        clientTest {
            server.config = TestBundle.json(treatmentLabel = "x".repeat(70_000))
            val client = startedClient()
            for (user in listOf(TestBundle.USER_IN_CONTROL, TestBundle.USER_IN_TREATMENT)) {
                client.identify(user)
                client.getString("checkout.label", "")
            }
            client.flushEvents()
            // Otherwise the experiment would lose the users of one allocation.
            for (type in listOf("decision", "exposure")) {
                val allocations = server.events(type).map { event ->
                    (event["layers"] as List<*>).map { (it as Map<*, *>)["allocationName"] }
                }
                assertEquals(listOf(listOf("Control"), listOf("Treatment")), allocations.map { names -> names.filterNotNull() })
            }
            assertEquals(emptyMap<String, Any?>(), server.events("decision").last()["assignments"])
        }

    @Test
    fun `with hundreds of layers, each is reported once, however often the screen is drawn`() =
        clientTest {
            server.config = TestBundle.withLayers(300)
            val client = startedClient()
            repeat(20) {
                for (i in 0 until 300) client.getString("parameter-$i", "")
                client.updateContext(mapOf("seconds" to it))
                passTime(1_000)
            }
            client.flushEvents()
            for (type in listOf("decision", "exposure")) {
                val layers = server.events(type).map { event -> (event["layers"] as List<*>).map { (it as Map<*, *>)["layerId"] } }
                assertEquals(type, List(300) { listOf("layer-$it") }, layers)
            }
            assertEquals(0, client.getDiagnostics().droppedEvents)
            val size = server.eventRequests.sumOf { it.body!!.size }
            assertTrue("$size bytes", size < 500_000)
        }

    @Test
    fun `a tracked event is not lost because of all the experiments the user is in`() =
        clientTest {
            server.config = TestBundle.withLayers(200)
            val client = startedClient()
            client.getString("parameter-1", "")
            client.getString("parameter-5", "")
            client.track("purchase", mapOf("receipt" to "x".repeat(50_000)))
            client.track("purchase", mapOf("receipt" to "x"))
            client.flushEvents()
            assertEquals(listOf(0, 200), server.events("track").map { (it["attribution"] as? List<*>).orEmpty().toSet().size })
        }

    @Test
    fun `requests grow again after a bad connection`() =
        clientTest {
            val client = startedClient()
            client.track("e")
            client.flushEvents()
            server.events.clear()
            server.onEvents = { throw SocketTimeoutException() }
            repeat(200) { client.track("e") }
            passTime(180_000)
            server.onEvents = { null }
            server.eventRequests.clear()
            client.flushEvents()
            assertEquals(200, server.events.size)
            assertTrue("${server.eventRequests.size} requests", server.eventRequests.size <= 10)
        }

    @Test
    fun `a server that takes no request at all does not get several for each event`() =
        clientTest {
            server.onEvents = { FakeServer.response(413) }
            val client = client()
            repeat(200) { client.track("e") }
            client.flushEvents()
            assertTrue("${server.eventRequests.size} requests", server.eventRequests.size <= 210)
        }

    @Test
    fun `an event that the server fails on does not hold up users who only stay for a moment`() =
        clientTest {
            server.onEvents = { if ("poison" in it.body!!.decodeToString()) FakeServer.response(500) else null }
            repeat(20) { session ->
                val client = startedClient()
                if (session == 0) client.track("poison")
                repeat(40) {
                    client.track("e")
                    passTime(1_000)
                }
                // The system ends the process, and this is what it leaves behind.
                val left = file("events.jsonl")?.readText()
                server.isOffline = true
                closeAll()
                server.isOffline = false
                file("events.jsonl")?.run { if (left == null) delete() else writeText(left) }
                passTime(4 * 3_600_000)
            }
            val delivered = server.events("track").size
            assertTrue("$delivered delivered", delivered >= 700)
        }

    @Test
    fun `an app that never leaves the foreground sends again an hour after a 403`() =
        clientTest {
            val client = startedClient()
            server.onEvents = { FakeServer.response(403) }
            client.track("a")
            passTime(3_000_000)
            assertEquals(1, server.eventRequests.size)
            server.onEvents = { null }
            client.track("b")
            passTime(1_000_000)
            assertEquals(listOf("a", "b"), server.events.map { it["event"] })
        }

    @Test
    fun `with cloud events disabled, what was tracked before is not sent either`() =
        clientTest {
            server.isOffline = true
            startedClient().run {
                track("before")
                closeAndFlush()
            }
            server.isOffline = false
            server.eventRequests.clear()
            startedClient { disableCloudEvents = true }.run {
                flushEvents()
                passTime(60_000)
                closeAndFlush()
            }
            assertEquals(0, server.eventRequests.size)
            startedClient().flushEvents()
            assertEquals(listOf("before"), server.events.map { it["event"] })
        }

    @Test
    fun `events from a moment without space are stored once there is some`() =
        clientTest {
            server.isOffline = true
            startedClient().run {
                track("before")
                closeAndFlush()
            }
            val file = file("events.jsonl")!!
            val client = startedClient()
            file.setWritable(false)
            repeat(5) { client.track("during-$it") }
            settle()
            file.setWritable(true)
            client.track("after")
            settle()
            assertEquals(listOf("before") + List(5) { "during-$it" } + "after", eventNamesIn(file))
        }

    @Test
    fun `an event is not both delivered and dropped`() =
        clientTest {
            for (type in listOf("track", "decision")) {
                server.isOffline = true
                val client = startedClient()
                repeat(1_000) {
                    if (type == "track") client.track("e") else client.decide(mapOf("userId" to "$it"), mapOf("checkout.label" to ""))
                }
                settle()
                server.isOffline = false
                server.latencyMs = 1_000
                server.events.clear()
                client.flushEventsAsync()
                settle()
                repeat(100) { client.track("late") }
                passTime(60_000)
                assertEquals(1_100, server.events.size + client.getDiagnostics().droppedEvents)
                assertEquals(100, server.events.count { it["event"] == "late" })
                client.closeAndFlush()
            }
        }

    @Test
    fun `a limit of the server is found once, and not kept for good`() =
        clientTest {
            server.onEvents = { if (FakeServer.eventsIn(it).size > 30) FakeServer.response(413) else null }
            val client = client()

            suspend fun sizesOf(count: Int): List<Int> {
                server.eventRequests.clear()
                repeat(count) { client.track("e") }
                client.flushEvents()
                return server.eventRequests.map { FakeServer.eventsIn(it).size }
            }
            assertEquals(listOf(100, 50) + List(8) { 25 }, sizesOf(200))
            server.onEvents = { null }
            assertEquals(listOf(100, 100, 100), sizesOf(300))
        }

    @Test
    fun `events from a moment without space are there on the next start`() =
        clientTest {
            server.isOffline = true
            startedClient().run {
                track("before")
                closeAndFlush()
            }
            file("events.jsonl")!!.setWritable(false)
            startedClient().run {
                track("during")
                closeAndFlush()
            }
            server.isOffline = false
            startedClient().flushEvents()
            assertEquals(listOf("before", "during"), server.events.map { it["event"] })
        }

    @Test
    fun `what a client leaves behind while the file cannot be read goes to the next one`() =
        clientTest {
            server.isOffline = true
            startedClient().run {
                track("before")
                closeAndFlush()
            }
            val file = file("events.jsonl")!!
            file.setReadable(false)
            val closed = client()
            val open = client()
            closed.track("left behind")
            settle()
            closed.closeAndFlush()
            file.setReadable(true)
            server.isOffline = false
            open.flushEvents()
            assertEquals(listOf("before", "left behind"), server.events.map { it["event"] })
        }

    @Test
    fun `events that were sent while the storage was broken are not sent again`() =
        clientTest {
            val client = startedClient()
            client.track("stored")
            settle()
            val file = file("events.jsonl")!!
            file.setWritable(false)
            file.parentFile!!.setWritable(false)
            client.track("not stored")
            client.flushEvents()
            assertEquals(2, server.events.size)
            file.parentFile!!.setWritable(true)
            file.setWritable(true)
            server.isOffline = true
            client.track("after")
            settle()
            assertEquals(listOf("after"), eventNamesIn(file))
        }

    @Test
    fun `an event that the server fails on does not hold up the others for good`() =
        clientTest {
            server.onEvents = { if ("poison" in it.body!!.decodeToString()) FakeServer.response(500) else null }
            val client = startedClient()
            client.track("poison")
            repeat(15) {
                repeat(10) { client.track("e") }
                passTime(600_000)
            }
            assertEquals(150, server.events.size)
            assertEquals(1, client.getDiagnostics().droppedEvents)
            assertEquals(0, client.getDiagnostics().queuedEvents)
        }

    @Test
    fun `an outage of the server costs no events`() =
        clientTest {
            server.onEvents = { FakeServer.response(500) }
            val client = startedClient()
            repeat(4) {
                repeat(5) { client.track("e") }
                passTime(24 * 3_600_000)
            }
            server.onEvents = { null }
            client.flushEvents()
            assertEquals(20, server.events.size)
            assertEquals(0, client.getDiagnostics().droppedEvents)
        }

    @Test
    fun `sends less at once over a slow connection`() =
        clientTest {
            server.onEvents = {
                val ms = it.body!!.size / 5L
                delay(minOf(ms, it.timeoutMs))
                if (ms > it.timeoutMs) throw SocketTimeoutException()
                null
            }
            server.isOffline = true
            val client = startedClient()
            repeat(100) { client.track("e", mapOf("text" to "x".repeat(3_000))) }
            settle()
            server.isOffline = false
            passTime(3_600_000)
            assertEquals(100, server.events.size)
        }

    @Test
    fun `an event that is too large for the server does not make later requests small`() =
        clientTest {
            server.onEvents = { if (it.body!!.size > 20_000) FakeServer.response(413) else null }
            val client = client()
            client.track("big", mapOf("text" to "x".repeat(30_000)))
            repeat(50) { client.track("small") }
            client.flushEvents()
            // Down to the large one alone, and then up again.
            assertEquals(
                listOf(51, 25, 12, 6, 3, 1, 1, 2, 4, 8, 16, 19),
                server.eventRequests.map { FakeServer.eventsIn(it).size },
            )
            assertEquals(50, server.events.size)
            assertEquals(1, client.getDiagnostics().droppedEvents)
        }

    @Test
    fun `a network that comes and goes does not cause a request each time`() =
        clientTest {
            server.isOffline = true
            val client = startedClient()
            client.track("a")
            client.flushEvents()
            val before = server.eventRequests.size + server.configRequests.size
            repeat(100) {
                network.becomeAvailable()
                passTime(100)
            }
            val requests = server.eventRequests.size + server.configRequests.size - before
            assertTrue("$requests", requests in 2..8)
        }

    @Test
    fun `flushes at the same time make one attempt`() =
        clientTest {
            server.isOffline = true
            server.latencyMs = 1_000
            val client = client()
            client.track("a")
            repeat(20) { scope.launch { client.flushEvents() } }
            passTime(60_000)
            assertEquals(1, server.eventRequests.size)
        }

    @Test
    fun `starts sending again after a 403`() =
        clientTest {
            server.onEvents = { FakeServer.response(403) }
            val client = startedClient()
            client.track("a")
            passTime(3_500_000)
            assertEquals(1, server.eventRequests.size)
            server.onEvents = { null }
            lifecycle.toBackground()
            lifecycle.toForeground()
            passTime(30_000)
            assertEquals(1, server.events.size)
        }

    @Test
    fun `the clock of a device that does not know the time yet does not make events old`() =
        clientTest {
            server.isOffline = true
            wallClockOffsetMs = -clock.nowMs()
            val client = client()
            client.track("a")
            settle()
            wallClockOffsetMs = 0
            server.isOffline = false
            client.flushEvents()
            assertEquals(1, server.events.size)
        }

    @Test
    fun `a file full of old events neither blocks the start nor stays`() =
        clientTest {
            client().run {
                track("a")
                settle()
            }
            val file = file("events.jsonl")!!
            val line = file.readText()
            file.writeText(line.replace("\"event\":\"a\"", "\"event\":\"${"x".repeat(60_000)}\"").repeat(400))
            closeAll()
            file.delete()
            file.writeText(line.replace("\"event\":\"a\"", "\"event\":\"${"x".repeat(60_000)}\"").repeat(400))
            assertTrue(file.length() > 20_000_000)

            server.isOffline = true
            val client = client()
            client.track("new")
            settle()
            assertTrue("${file.length()}", file.length() < 11_000_000)
            server.isOffline = false
            client.flushEvents()
            assertEquals("new", server.events.last()["event"])
            assertNull(file("events.jsonl"))
        }

    @Test
    fun `events that cannot be read now are not deleted`() =
        clientTest {
            client().run {
                track("old")
                settle()
                closeAndFlush()
            }
            val file = file("events.jsonl")!!
            val content = file.readText()
            // Exists, but reading it fails.
            file.delete()
            file.mkdirs()
            val client = client()
            client.track("new")
            client.flushEvents()
            assertEquals(listOf("new"), server.events.map { it["event"] })
            file.delete()
            file.writeText(content)
            client.track("newer")
            client.flushEvents()
            assertEquals(listOf("new", "old", "newer"), server.events.map { it["event"] })
        }

    private fun assertAllGoodOnesArrive(names: List<String>) =
        clientTest {
            server.onEvents = { if ("poison" in it.body!!.decodeToString()) FakeServer.response(500) else null }
            val client = startedClient()
            names.forEach { client.track(it) }
            // Nothing else happens. The app is just open.
            passTime(86_400_000L)
            assertEquals("$names", names.count { "poison" !in it }, server.events.size)
        }

    @Test
    fun `events that the server fails on hold back none of the others, wherever they are`() {
        for (count in 2..6) {
            for (mask in 1 until (1 shl count) - 1) {
                assertAllGoodOnesArrive(List(count) { if (mask shr it and 1 == 1) "poison" else "good" })
            }
        }
        for (count in listOf(64, 100, 101, 150)) {
            for (place in listOf(0, count / 2, count - 1)) {
                assertAllGoodOnesArrive(List(count) { if (it == place) "poison" else "good" })
            }
        }
    }

    @Test
    fun `tries less and less often what a slow connection could not do`() =
        clientTest {
            var timeouts = 0
            server.onEvents = {
                val ms = it.body!!.size / 4L
                delay(minOf(ms, it.timeoutMs))
                if (ms > it.timeoutMs) {
                    timeouts++
                    throw SocketTimeoutException()
                }
                null
            }
            server.isOffline = true
            val client = startedClient()
            repeat(1_000) { client.track("e", mapOf("text" to "x".repeat(300))) }
            settle()
            server.isOffline = false
            passTime(600_000)
            assertEquals(1_000, server.events.size)
            assertTrue("$timeouts timeouts", timeouts in 2..5)
        }

    @Test
    fun `one timeout does not make requests small for long`() =
        clientTest {
            server.latencyMs = 300
            val client = startedClient()
            // Only one event gets through before the network goes away.
            client.track("first")
            client.flushEventsAsync()
            passTime(100)
            client.track("second")
            passTime(250)
            assertEquals(1, server.events.size)
            server.isOffline = true
            repeat(600) { client.track("e") }
            passTime(60_000)
            server.isOffline = false
            server.eventRequests.clear()
            var requests = 0
            server.onEvents = {
                if (requests++ == 0) {
                    delay(it.timeoutMs)
                    throw SocketTimeoutException()
                }
                null
            }
            passTime(600_000)
            assertEquals(602, server.events.size)
            assertTrue("$requests requests", requests <= 12)
        }

    @Test
    fun `a server that fails at random for a while costs no events`() {
        for (seed in 0 until 20) {
            clientTest {
                val random = Random(seed)
                val end = clock.elapsedMs() + 1_200_000
                server.onEvents = { if (clock.elapsedMs() < end && random.nextBoolean()) FakeServer.response(500) else null }
                val client = startedClient()
                repeat(240) {
                    client.track("e")
                    passTime(5_000)
                }
                passTime(3_600_000)
                assertEquals("seed $seed", 240, server.events.size)
            }
        }
    }
}
