package io.traffical.core.internal

import io.traffical.core.internal.bundle.BundleParser
import io.traffical.core.internal.bundle.BundleRejectedException
import io.traffical.core.internal.engine.Evaluation
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonWriter
import io.traffical.spec.JsonObject
import io.traffical.spec.SpecFixtures
import io.traffical.spec.asObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.Random

class BundleParserTest {
    private fun bundle(
        policy: String = "",
        allocation: String = """"overrides":{"p":"on"}""",
        parameter: String = """"default":"off"""",
        unitKey: String = "",
    ) = """
        {"version":"1","hashing":{"unitKey":"userId","bucketCount":10},
         "parameters":[{"key":"p","layerId":"l",$parameter}],
         "layers":[{"id":"l"$unitKey,"policies":[{"id":"x","state":"running","conditions":[],
           "allocations":[{"name":"a","bucketRange":[0,9],$allocation}]$policy}]}]}
        """.trimIndent()

    private fun value(
        json: String,
        context: JsonObject = mapOf("userId" to "u"),
    ): Any? {
        val decision = Evaluation.evaluate(BundleParser.parse(json), context).decide("d", "t", mapOf("p" to "caller"))
        return decision.assignments["p"]
    }

    private fun rejectedPath(json: String): String = assertThrows(BundleRejectedException::class.java) { BundleParser.parse(json) }.path

    @Test
    fun `accepts the smallest useful bundle`() {
        assertEquals("on", value(bundle()))
        assertEquals("off", value(bundle(), context = emptyMap()))
    }

    @Test
    fun `names the node that made it reject the bundle`() {
        assertEquals("", rejectedPath("[]"))
        assertEquals("", rejectedPath("{"))
        assertEquals("hashing", rejectedPath("{}"))
        assertEquals("parameters[0].default", rejectedPath(bundle(parameter = """"type":"string"""")))
        assertEquals("layers[0].unitKey", rejectedPath(bundle(unitKey = ""","unitKey":null""")))
        assertEquals("layers[0].policies[0].conditions", rejectedPath(bundle(policy = ""","conditions":{}""")))
        assertEquals("layers[0].policies[0].allocations[0].overrides", rejectedPath(bundle(allocation = """"overrides":null""")))
        assertEquals("layers[0].policies[0].allocations[0].bucketRange", rejectedPath(bundle(allocation = """"bucketRange":[3,1]""")))
    }

    /** The other SDKs do not either: one odd policy must not cost an app all of its config. */
    @Test
    fun `an odd eligible range does not make it reject the bundle`() {
        val expected =
            mapOf(
                """{"start":0,"end":-1}""" to "off",
                """{"start":500,"end":10}""" to "off",
                """{"start":-1,"end":999}""" to "on",
                """{"start":-0.5,"end":999.5}""" to "on",
                """{"start":0}""" to "on",
                """{"end":-1}""" to "off",
                """{"start":1e999}""" to "on",
                "{}" to "on",
                "[5]" to "on",
                "7" to "on",
            )
        for ((range, value) in expected) assertEquals(value, value(bundle(policy = ""","eligibleBucketRange":$range""")), range)
    }

    @Test
    fun `conditions can be left out`() {
        assertEquals("on", value(bundle(policy = ""","conditions":null""")))
    }

    @Test
    fun `refuses a bundle that is far too large`() {
        assertThrows(BundleRejectedException::class.java) { BundleParser.parse(" ".repeat(4_000_001)) }
        val manyValues = "0,".repeat(600_000)
        assertThrows(BundleRejectedException::class.java) { BundleParser.parse(bundle(policy = ""","x":[${manyValues}0]""")) }
    }

    @Test
    fun `reads an eligible range as an object or as a pair`() {
        for (range in listOf("""{"start":0,"end":9}""", "[0,9]")) {
            assertEquals("on", value(bundle(policy = ""","eligibleBucketRange":$range""")))
        }
        assertEquals("off", value(bundle(policy = ""","eligibleBucketRange":[10,20]""")))
        assertEquals("on", value(bundle(policy = ""","eligibleBucketRange":null""")))
    }

    @Test
    fun `a number that is not usable counts as absent`() {
        assertEquals("caller", value(bundle(parameter = """"default":1e999""", policy = ""","eligibleBucketRange":[10,20]""")))
        assertEquals("off", value(bundle(allocation = """"overrides":{"p":-1e999}""")))
    }

    @Test
    fun `a broken model or entity setup falls back to bucket ranges`() {
        assertEquals("on", value(bundle(policy = ""","contextualModel":{"gamma":1e999,"coefficients":{}}""")))
        assertEquals("on", value(bundle(policy = ""","contextualModel":"none"""")))
        assertEquals("on", value(bundle(policy = ""","entityConfig":{"entityKeys":["userId"],"resolutionMode":"later"}""")))
    }

    /** Whatever arrives, the parser either rejects it or returns a bundle that evaluates. */
    @Test
    fun `mutated bundles are rejected or evaluate`() {
        val iterations = System.getProperty("traffical.fuzzIterations")?.toInt() ?: 20_000
        val random = Random(System.getProperty("traffical.fuzzSeed")?.toLong() ?: 11)
        val sources = SpecFixtures.names.filter { it.startsWith("bundle_") }.map { SpecFixtures.json(it) }
        val context =
            mapOf("userId" to "u-1", "productId" to "p", "count" to 1e18, "country" to "DE", "user" to mapOf("tier" to listOf(1.0)))
        var accepted = 0
        repeat(iterations) {
            val mutated = JsonWriter.write(mutate(sources[random.nextInt(sources.size)], random)).replace("\"@huge\"", "1e999")
            try {
                val bundle = BundleParser.parse(mutated)
                accepted++
                val defaults = bundle.parameters.associate { it.key to null }
                Evaluation.evaluate(bundle, context).decide("d", "t", defaults)
            } catch (_: BundleRejectedException) {
                // One of the two allowed outcomes.
            } catch (e: Throwable) {
                throw AssertionError("failed on $mutated", e)
            }
        }
        assert(accepted > iterations / 10) { "only $accepted of $iterations were accepted, so the engine was hardly tested" }
    }

    private fun mutate(
        value: Any?,
        random: Random,
    ): Any? {
        if (random.nextInt(60) == 0) return junk[random.nextInt(junk.size)]
        return when (value) {
            is Map<*, *> -> value.asObject().filter { random.nextInt(150) != 0 }.mapValues { mutate(it.value, random) }
            is List<*> -> value.map { mutate(it, random) }
            else -> value
        }
    }

    private companion object {
        val junk =
            listOf(
                null, "", " ", "x", "@huge", true, 0.0, -1.0, 0.5, 1e18, 9007199254740992.0, 4e9, 5e-324,
                emptyList<Any?>(), emptyMap<String, Any?>(), listOf(null), listOf("userId"), mapOf("a" to 1.0), listOf(0.0, 1e15),
            )
    }

    @Test
    fun `reading is independent of member order`() {
        val source = SpecFixtures.json("bundle_basic.json")
        val reversed = source.entries.reversed().associate { it.key to it.value }
        val context = mapOf("userId" to "user-abc")
        val decide = { json: JsonObject ->
            val bundle = BundleParser.parse(JsonWriter.write(json))
            Evaluation.evaluate(bundle, context).decide("d", "t", bundle.parameters.associate { it.key to null }).assignments
        }
        assertEquals(decide(source), decide(reversed))
        assertEquals(source, JsonReader.parse(JsonWriter.write(source)))
    }
}
