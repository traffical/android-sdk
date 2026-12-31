package io.traffical.android

import io.traffical.android.internal.platform.Storage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class IdentityTest {
    @Test
    fun `the anonymous ID stays the same across restarts, projects and users`() =
        clientTest {
            val first = client()
            assertNull(first.getStableId())
            settle()
            val id = first.getStableId()
            assertNotNull(id)
            first.identify("user")
            first.reset()
            settle()
            assertEquals(id, first.getStableId())
            val second = client(env = "staging")
            settle()
            assertEquals(id, second.getStableId())
        }

    @Test
    fun `the user is remembered, and forgotten on reset`() =
        clientTest {
            val first = client()
            first.initialize()
            first.identify("user-x")
            settle()
            assertEquals("user-x", first.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
            first.closeAndFlush()

            val second = client()
            second.initialize()
            assertEquals("user-x", second.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
            second.reset()
            assertEquals(second.getStableId(), second.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
            second.closeAndFlush()

            val third = client()
            third.initialize()
            assertEquals(third.getStableId(), third.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
        }

    @Test
    fun `a user set before the stored one was read wins`() =
        clientTest {
            client().run {
                initialize()
                identify("old")
                closeAndFlush()
            }
            val client = client()
            client.identify("new")
            client.initialize()
            assertEquals("new", client.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
            client.closeAndFlush()
            val next = client()
            next.reset()
            next.initialize()
            assertEquals(next.getStableId(), next.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
        }

    @Test
    fun `a unit in the context wins over the identity`() =
        clientTest {
            val client = client()
            client.initialize()
            client.identify("identified")
            client.setContext(mapOf("userId" to "from-context"))
            assertEquals("from-context", client.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
            client.track("e")
            client.flushEvents()
            assertEquals("from-context", server.events("track").single()["unitKey"])
            client.setContext(mapOf("userId" to ""))
            assertEquals("identified", client.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
        }

    @Test
    fun `works without any storage`() =
        clientTest {
            // A file where the directories should be.
            directory.deleteRecursively()
            directory.writeText("")
            val client = client()
            assertTrue(client.waitForReady())
            assertNotNull(client.getStableId())
            client.identify(TestBundle.USER_IN_TREATMENT)
            assertEquals("Get it now", client.getString("checkout.label", ""))
            client.flushEvents()
            assertEquals(2, server.events.size)
            client.closeAndFlush()
        }

    @Test
    fun `clients created at the same moment share the anonymous ID`() =
        clientTest {
            val clients = List(5) { client(env = "env-$it") }
            settle()
            assertEquals(1, clients.map { it.getStableId() }.toSet().size)
            assertEquals(1, directory.walkTopDown().count { it.name == "stable-id" })
            assertEquals(emptyList<File>(), directory.walkTopDown().filter { it.extension == "tmp" }.toList())
        }

    @Test
    fun `an anonymous ID that cannot be read now is not replaced`() =
        clientTest {
            val id = "from-an-earlier-process"
            // Exists, but reading it fails.
            val file = File(directory, "files/stable-id")
            file.mkdirs()
            val second = startedClient()
            assertNotNull(second.getStableId())
            assertNotEquals(id, second.getStableId())
            assertTrue(file.isDirectory)
            // Once it works, on the next return to the app, the installation is itself again.
            file.delete()
            file.writeText(id)
            lifecycle.toForeground()
            settle()
            assertEquals(id, second.getStableId())
            assertEquals(id, second.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
        }

    @Test
    fun `an anonymous ID that could not be stored is stored later`() =
        clientTest {
            directory.deleteRecursively()
            directory.writeText("")
            val client = client()
            client.identify("user")
            settle()
            val id = client.getStableId()
            directory.delete()
            lifecycle.toForeground()
            settle()
            assertEquals(id, client.getStableId())
            assertEquals(id, file("stable-id")!!.readText())
            assertEquals("user", file("user-id")!!.readText())
        }

    @Test
    fun `identify and reset replace a unit that was set as context`() =
        clientTest {
            val client = startedClient()

            fun unit() = client.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue
            client.setContext(mapOf("userId" to "alice", "plan" to "pro"))
            assertEquals("alice", unit())
            client.identify("bob")
            assertEquals("bob", unit())
            assertTrue(client.getBoolean("search.enabled", false))
            client.setContext(mapOf("userId" to "alice"))
            client.reset()
            assertEquals(client.getStableId(), unit())
        }

    @Test
    fun `device info never names the unit`() =
        clientTest {
            deviceInfo = mapOf("userId" to "device")
            val client = startedClient()
            client.identify("bob")
            client.track("e")
            assertEquals("bob", client.decide(mapOf("checkout.label" to "")).metadata.unitKeyValue)
            client.flushEvents()
            assertEquals(setOf<Any?>("bob"), server.events.map { it["unitKey"] }.toSet())
        }

    @Test
    fun `an event belongs to the user of its moment, also before the stored user is known`() =
        clientTest {
            startedClient().run {
                identify("old")
                closeAndFlush()
            }
            val client = client()
            client.track("stored user")
            client.identify("new")
            client.track("new user")
            client.reset()
            client.track("nobody")
            client.flushEvents()
            assertEquals(listOf("old", "new", client.getStableId()), server.events.map { it["unitKey"] })
        }

    @Test
    fun `an event waits for the config if only that can tell the unit`() =
        clientTest {
            server.config = TestBundle.json().replace("\"unitKey\": \"userId\"", "\"unitKey\": \"deviceId\"")
            val client = client()
            // No guess is right for every project.
            client.setContext(mapOf("userId" to "crm-42", "deviceId" to "d-1"))
            client.track("first launch")
            client.initialize()
            client.track("later")
            client.getString("checkout.label", "")
            client.closeAndFlush()
            val next = client()
            next.setContext(mapOf("userId" to "crm-42"))
            next.track("next launch")
            next.flushEvents()
            val units = server.events("track").associate { it["event"] to it["unitKey"] }
            assertEquals(mapOf("first launch" to "d-1", "later" to "d-1", "next launch" to next.getStableId()), units)
            assertEquals(setOf<Any?>("d-1"), server.events("decision").map { it["unitKey"] }.toSet())
        }

    @Test
    fun `identify replaces the unit in the context, and nothing else, whether the config is there or not`() =
        clientTest {
            server.config =
                TestBundle
                    .json()
                    .replace("\"unitKey\": \"userId\"", "\"unitKey\": \"deviceId\"")
                    .replace("\"field\": \"plan\"", "\"field\": \"userId\"")
                    .replace("\"value\": \"pro\"", "\"value\": \"crm-42\"")
            for (isEarly in listOf(true, false)) {
                val client = client(env = "early-$isEarly")
                if (!isEarly) client.initialize()
                client.setContext(mapOf("userId" to "crm-42", "deviceId" to "before"))
                client.identify("device-1")
                client.updateContext(mapOf("plan" to "pro"))
                client.initialize()

                fun unit(): String {
                    val details = client.getBooleanDetails("search.enabled", false)
                    assertTrue("early: $isEarly", details.value)
                    return details.decision!!.metadata.unitKeyValue
                }
                assertEquals("device-1", unit())
                client.track("device-1")
                // What the app sets later wins, also if it is what was there before.
                client.setContext(mapOf("userId" to "crm-42", "deviceId" to "before"))
                assertEquals("before", unit())
                client.identify("device-2")
                assertEquals("device-2", unit())
                client.setContext(mapOf("userId" to "crm-42", "deviceId" to "before"))
                assertEquals("before", unit())
                client.track("before")
                client.reset()
                assertEquals(client.getStableId(), unit())
                client.updateContext(mapOf("deviceId" to "before"))
                assertEquals("before", unit())
                client.flushEvents()
            }
            assertEquals(4, server.events("track").size)
            for (event in server.events("track")) assertEquals(event["event"], event["unitKey"])
        }

    @Test
    fun `a user that cannot be stored is not replaced by the one before`() =
        clientTest {
            val client = startedClient()
            client.identify("alice")
            settle()
            // There is no space for a second file.
            val blocker = File(file("user-id")!!.path + ".tmp/x")
            blocker.mkdirs()
            client.identify("bob")
            settle()
            assertNull(file("user-id"))
            blocker.parentFile!!.deleteRecursively()
            lifecycle.toBackground()
            lifecycle.toForeground()
            settle()
            client.closeAndFlush()
            val next = startedClient()
            next.track("purchase")
            next.flushEvents()
            assertEquals("bob", server.events("track").single()["unitKey"])
        }

    @Test
    fun `works on a device that cannot say where the storage is`() =
        clientTest {
            storage =
                object : Storage {
                    override fun backedUpDirectory(): File = throw IllegalStateException("No data directory found")

                    override fun privateDirectory(): File = throw IllegalStateException("No data directory found")

                    override fun processSuffix() = ""
                }
            val client = startedClient()
            assertNotNull(client.getStableId())
            client.track("a")
            client.flushEvents()
            assertEquals(client.getStableId(), server.events("track").single()["unitKey"])
        }

    @Test
    fun `a user that is identified again on every start is not lost when the disk is full`() =
        clientTest {
            startedClient().run {
                identify("user-2")
                closeAndFlush()
            }
            val blocker = File(file("user-id")!!.path + ".tmp/x")
            blocker.mkdirs()
            startedClient().run {
                identify("user-2")
                closeAndFlush()
            }
            assertEquals("user-2", file("user-id")!!.readText())
        }

    @Test
    fun `the anonymous ID does not change while the client runs, whatever happens to the file`() =
        clientTest {
            File(directory, "files").mkdirs()
            val stored = File(directory, "files/stable-id")
            stored.writeText("from-an-earlier-run")
            val client = startedClient()
            client.identify("user-1")
            settle()
            // Now nothing can be written, and later nothing can be read either.
            File(file("user-id")!!.path + ".tmp/x").mkdirs()
            client.identify("user-2")
            settle()
            stored.setReadable(false)
            lifecycle.toBackground()
            lifecycle.toForeground()
            settle()
            client.reset()
            assertEquals("from-an-earlier-run", client.getStableId())
            stored.setReadable(true)
            assertEquals("from-an-earlier-run", stored.readText())
        }
}
