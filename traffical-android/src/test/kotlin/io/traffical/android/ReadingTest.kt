package io.traffical.android

import io.traffical.core.DecisionReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingTest {
    @Test
    fun `returns defaults before a config is loaded`() =
        clientTest {
            val client = client()
            val details = client.getStringDetails("checkout.label", "Default")
            assertEquals("Default", details.value)
            assertEquals(DecisionReason.NO_BUNDLE, details.reason)
            assertNull(details.error)
            assertEquals(mapOf("checkout.label" to "Default"), client.getParams(mapOf("checkout.label" to "Default")))
        }

    @Test
    fun `reads every type`() =
        clientTest {
            val client = client()
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)
            assertEquals("Get it now", client.getString("checkout.label", ""))
            assertEquals(3, client.getInt("checkout.columns", 0))
            assertEquals(3L, client.getLong("checkout.columns", 0))
            assertEquals(3.0, client.getDouble("checkout.columns", 0.0), 0.0)
            assertEquals(0.5, client.getDouble("home.ratio", 0.0), 0.0)
            assertEquals(false, client.getBoolean("search.enabled", true))
            assertEquals(true, client.getBoolean("search.enabled", false, mapOf("plan" to "pro")))
            assertEquals(mapOf("max" to 10.0), client.getJsonObject("search.limits", emptyMap()))
            assertEquals(listOf("title"), client.getJsonArray("search.fields", emptyList()))
        }

    @Test
    fun `tells why a value is what it is`() =
        clientTest {
            val client = client()
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)

            val resolved = client.getStringDetails("checkout.label", "")
            assertEquals(DecisionReason.RESOLVED, resolved.reason)
            assertEquals("layer_checkout", resolved.layer?.layerId)
            assertEquals("Treatment", resolved.layer?.allocationName)

            val unmatched = client.getBooleanDetails("search.enabled", true)
            assertEquals(DecisionReason.DEFAULT, unmatched.reason)
            assertNull(unmatched.error)
            assertEquals("layer_search", unmatched.layer?.layerId)

            val unknown = client.getStringDetails("no.such", "x")
            assertEquals("x", unknown.value)
            assertEquals(ParameterError.NOT_FOUND, unknown.error)
            assertNull(unknown.decision)

            val mismatch = client.getIntDetails("checkout.label", 7)
            assertEquals(7, mismatch.value)
            assertEquals(ParameterError.TYPE_MISMATCH, mismatch.error)
        }

    @Test
    fun `the same read returns the same decision`() =
        clientTest {
            val client = client()
            client.initialize()
            val first = client.decide(mapOf("plan" to "pro"), mapOf("checkout.label" to "", "search.enabled" to false))
            val second = client.decide(mapOf("plan" to "pro"), mapOf("checkout.label" to "", "search.enabled" to false))
            assertSame(first, second)
            val other = client.decide(mapOf("plan" to "free"), mapOf("checkout.label" to "", "search.enabled" to false))
            assertNotEquals(first.decisionId, other.decisionId)
        }

    @Test
    fun `a decision is made again after an hour`() =
        clientTest {
            server.config = TestBundle.json()
            val client = client()
            client.initialize()
            val first = client.decide(mapOf("checkout.label" to ""))
            passTime(3_599_000)
            assertEquals(first.decisionId, client.decide(mapOf("checkout.label" to "")).decisionId)
            passTime(1_000)
            assertNotEquals(first.decisionId, client.decide(mapOf("checkout.label" to "")).decisionId)
        }

    @Test
    fun `context for one call wins over the context of the client, which wins over the device`() =
        clientTest {
            deviceInfo = mapOf("plan" to "pro")
            val client = client()
            client.initialize()
            assertTrue(client.getBoolean("search.enabled", false))
            client.setContext(mapOf("plan" to "free"))
            assertEquals(false, client.getBoolean("search.enabled", false))
            assertEquals(true, client.getBoolean("search.enabled", false, mapOf("plan" to "pro")))
            client.updateContext(mapOf("country" to "DE"))
            assertEquals(false, client.getBoolean("search.enabled", false))
            client.setContext(emptyMap())
            assertTrue(client.getBoolean("search.enabled", false))
        }

    @Test
    fun `overrides win over the config, and work without one`() =
        clientTest {
            val client = client()
            client.applyOverrides(mapOf("checkout.label" to "Forced", "checkout.columns" to 9, "no.such" to true))
            assertEquals("Forced", client.getString("checkout.label", ""))
            assertEquals(mapOf("checkout.label" to "Forced"), client.getParams(mapOf("checkout.label" to "")))
            client.initialize()
            client.identify(TestBundle.USER_IN_TREATMENT)
            assertEquals("Forced", client.getString("checkout.label", ""))
            assertEquals(9, client.getInt("checkout.columns", 0))
            assertEquals(true, client.getBoolean("no.such", false))
            client.clearOverrides()
            assertEquals("Get it now", client.getString("checkout.label", ""))
        }

    @Test
    fun `survives anything the app passes in`() =
        clientTest {
            val client = client()
            client.initialize()
            val cyclic = HashMap<String, Any?>().also { it["self"] = it }
            val throwing = object : AbstractMap<String, Any?>() {
                override val entries get() = error("broken map")
            }
            val strange = Any()

            assertEquals(client.getString("checkout.label", "d"), client.getString("checkout.label", "d", cyclic))
            assertEquals("d", client.getString("checkout.label", "d", throwing))
            assertEquals(DecisionReason.ERROR, client.decide(throwing, mapOf("a" to 1)).metadata.reason)
            assertEquals(1, client.decide(throwing, mapOf("a" to 1)).getInt("a", 0))
            assertSame(strange, client.decide(mapOf("a" to strange)).assignments["a"])
            client.setContext(cyclic)
            client.setContext(throwing)
            client.track("event", cyclic)
            client.track("event", throwing)
            client.track("")
            client.identify(" ")
            settle()
            assertTrue(client.getDiagnostics().resolutionErrors > 0)
        }

    @Test
    fun `nothing that is returned gives access to the state`() =
        clientTest {
            val client = startedClient()
            client.applyOverrides(mapOf("checkout.columns" to 5))
            val maps = listOf(client.getOverrides(), client.decide(mapOf("checkout.columns" to 0)).assignments)
            for (map in maps) {
                @Suppress("UNCHECKED_CAST")
                assertThrows(UnsupportedOperationException::class.java) { (map as MutableMap<String, Any?>)["checkout.columns"] = 6.0 }
            }
            assertEquals(5, client.getInt("checkout.columns", 0))
        }
}
