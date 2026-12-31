package io.traffical.core.internal

import io.traffical.core.LayerResolution
import io.traffical.core.internal.bundle.BundleParser
import io.traffical.core.internal.engine.Evaluation
import io.traffical.core.internal.event.Attribution
import io.traffical.core.internal.event.EventFactory
import io.traffical.core.internal.event.EventIds
import io.traffical.core.internal.event.EventSource
import io.traffical.core.internal.event.Exposures
import io.traffical.core.internal.event.IsoTimestamp
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonWriter
import io.traffical.spec.EventSpec
import io.traffical.spec.JsonObject
import io.traffical.spec.SpecFixtures
import io.traffical.spec.asObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Random

class EventsTest {
    private val factory = EventFactory(EventSource("org", "proj", "production", "android", "1.2.3"))
    private val timestamp = "2026-01-31T09:05:07.042Z"
    private val decision =
        Evaluation
            .evaluate(BundleParser.parse(SpecFixtures.text("bundle_basic.json")), mapOf("userId" to "user-abc"))
            .decide("dec_1", timestamp, mapOf("ui.primaryColor" to "red"))

    private fun onTheWire(event: JsonObject): JsonObject = JsonReader.parse(JsonWriter.write(event)).asObject().also(EventSpec::assertValid)

    @Test
    fun `a decision event carries its own ID, the assignments and the layers it is about`() {
        val event = onTheWire(factory.decision(decision, latencyMs = 3))
        assertEquals("dec_1", event["id"])
        assertEquals(timestamp, event["timestamp"])
        assertEquals("user-abc", event["unitKey"])
        assertEquals(listOf("ui.primaryColor"), event["requestedParameters"])
        assertEquals(2, decision.metadata.layers.size)
        assertEquals(listOf("layer_ui"), (event["layers"] as List<*>).map { it.asObject()["layerId"] })
        assertEquals("android", event["sdkName"])
    }

    @Test
    fun `an exposure refers to its decision`() {
        val layers = Exposures.newlyExposed(decision) { true }
        val event = onTheWire(factory.exposure("exp_1", timestamp, decision, layers))
        assertEquals("exp_1", event["id"])
        assertEquals("dec_1", event["decisionId"])
        assertEquals(listOf("layer_ui"), (event["layers"] as List<*>).map { it.asObject()["layerId"] })
    }

    @Test
    fun `a tracked event leaves out what was not given`() {
        val bare = onTheWire(factory.track("trk_1", timestamp, "u", "purchase", null, null, null, null, emptyList(), null))
        assertEquals(
            setOf("type", "id", "orgId", "projectId", "env", "unitKey", "timestamp", "event", "sdkName", "sdkVersion"),
            bare.keys,
        )
        val full =
            onTheWire(
                factory.track(
                    id = "trk_2",
                    timestamp = timestamp,
                    unitKey = "u",
                    event = "purchase",
                    properties = mapOf("sku" to "a", "bad" to Double.NaN),
                    decisionId = "dec_1",
                    value = 9.5,
                    values = mapOf("margin" to 2.0),
                    attribution = listOf(Attribution("l", "p", "policy", "a", null)),
                    eventTimestamp = timestamp,
                ),
            )
        assertEquals(9.5, full["value"])
        assertEquals(mapOf("sku" to "a", "bad" to null), full["properties"])
        assertEquals(
            listOf(mapOf("layerId" to "l", "policyId" to "p", "policyKey" to "policy", "allocationName" to "a")),
            full["attribution"],
        )
    }

    @Test
    fun `an exposure key tells units, layers, policies and allocations apart, and nothing else`() {
        fun layer(
            layerId: String = "l",
            policyId: String = "p",
            allocationName: String = "a",
            unitKeyValue: String? = null,
            entityId: String? = null,
        ) = LayerResolution(
            layerId = layerId,
            bucket = 1,
            policyId = policyId,
            allocationName = allocationName,
            unitKeyValue = unitKeyValue,
            entityId = entityId,
        )
        val key = Exposures.key("u", layer())
        assertNotEquals(key, Exposures.key("v", layer()))
        assertNotEquals(key, Exposures.key("u", layer(layerId = "l2")))
        assertNotEquals(key, Exposures.key("u", layer(policyId = "p2")))
        assertNotEquals(key, Exposures.key("u", layer(allocationName = "a2")))
        assertNotEquals(key, Exposures.key("u", layer(unitKeyValue = "m1")))
        assertEquals(key, Exposures.key("u", layer(entityId = "shoe")))
        // Two users in the same store are two exposures.
        assertNotEquals(Exposures.key("u", layer(unitKeyValue = "m1")), Exposures.key("v", layer(unitKeyValue = "m1")))
        assertNotEquals(Exposures.key("a", layer(layerId = "|1:b")), Exposures.key("a|", layer(layerId = "1:b")))
    }

    @Test
    fun `a decision without a unit has no exposure, and marks none as seen`() {
        val bundle = BundleParser.parse(SpecFixtures.text("bundle_per_layer_unit_key.json"))
        val context = mapOf("merchantId" to "merchant-1")
        val withoutUser = Evaluation.evaluate(bundle, context).decide("dec_1", timestamp, bundle.parameters.associate { it.key to null })
        assertTrue(withoutUser.metadata.layers.any { it.allocationName != null })
        assertEquals(emptyList<LayerResolution>(), Exposures.newlyExposed(withoutUser) { fail("marked as seen") })
    }

    @Test
    fun `IDs have a prefix, sort by time and do not repeat`() {
        var now = 1_700_000_000_000
        val ids = EventIds { now++ }
        val made = List(5_000) { ids.decision() }
        assertTrue(made.all { Regex("dec_[0-9A-HJKMNP-TV-Z]{26}").matches(it) })
        assertEquals(made, made.sorted())
        assertEquals(made.size, made.toSet().size)
        // The example of the ULID specification.
        assertTrue(EventIds { 1_469_918_176_385 }.track().startsWith("trk_01ARYZ6S41"))
        assertTrue(ids.exposure().startsWith("exp_") && ids.assignment().startsWith("asn_"))
    }

    @Test
    fun `timestamps match java time`() {
        val format = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
        val random = Random(5)
        val limit = Instant.parse("9999-12-31T23:59:59.999Z").toEpochMilli()
        val samples = listOf(0L, -1L, 951_782_400_000L, 4_107_542_400_000L, limit) + List(20_000) { (random.nextDouble() * limit).toLong() }
        for (sample in samples) assertEquals(format.format(Instant.ofEpochMilli(sample)), IsoTimestamp.format(sample))
        assertEquals("+010000-01-01T00:00:00.000Z", IsoTimestamp.format(limit + 1))
        IsoTimestamp.format(Long.MIN_VALUE)
        IsoTimestamp.format(Long.MAX_VALUE)
    }
}
