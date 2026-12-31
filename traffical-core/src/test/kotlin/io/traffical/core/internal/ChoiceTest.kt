package io.traffical.core.internal

import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution
import io.traffical.core.internal.bundle.BundleParser
import io.traffical.core.internal.engine.Contextual
import io.traffical.core.internal.engine.EdgeResult
import io.traffical.core.internal.engine.Evaluation
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import java.time.Duration

/** How adaptive policies choose, where neither the vectors nor the parity cases look closely. */
class ChoiceTest {
    @Test
    fun `gamma has a lower limit of 1e-10`() {
        // At this scale, a limit of 1e-9 or none at all would give another result.
        val probabilities = Contextual.softmax(doubleArrayOf(0.0, 1e-10), gamma = 0.0)
        assertEquals(Math.E / (1 + Math.E), probabilities[1], 1e-12)
    }

    @Test
    fun `scores that overflow make all allocations equally likely`() {
        for (scores in listOf(doubleArrayOf(Double.NaN, 1.0), doubleArrayOf(Double.POSITIVE_INFINITY, 0.0))) {
            assertArrayEquals(doubleArrayOf(0.5, 0.5), Contextual.softmax(scores, 1.0))
        }
        val model =
            """"contextualModel":{"gamma":1,"actionProbabilityFloor":0,"defaultAllocationScore":0,
            "coefficients":{"a":{"intercept":0,"numeric":[{"key":"n","coef":1e300,"missing":0}]}}}"""
        val names = (0 until 200).map { decide(policy(model), mapOf("u" to "user-$it", "n" to 1e300)).matched() }
        assertEquals(setOf(0.5), names.map { it.probability }.toSet())
        assertEquals(setOf("a", "b"), names.map { it.allocationName }.toSet())
    }

    @Test
    fun `a coefficient without a value for missing features counts as 0`() {
        val model =
            """"contextualModel":{"gamma":1,"actionProbabilityFloor":0,"defaultAllocationScore":0,
            "coefficients":{"a":{"intercept":0,"numeric":[{"key":"n","coef":3}],"categorical":[{"key":"c","values":{"x":1}}]}}}"""
        val a = decide(policy(model), mapOf("u" to "user-1", "n" to 1.0, "c" to "x")).matched()
        assertEquals(Math.exp(4.0) / (1 + Math.exp(4.0)), if (a.allocationName == "a") a.probability!! else 1 - a.probability!!, 1e-12)
        assertEquals(0.5, decide(policy(model), mapOf("u" to "user-1")).matched().probability!!, 1e-12)
    }

    @Test
    fun `large models are scored in time`() {
        val categorical = (1..2_000).joinToString(",") { """{"key":"n","values":{"$it":1},"missing":0}""" }
        val allocations = (1..5_000).joinToString(",") { """{"name":"a","bucketRange":[0,9]}""" }
        val model =
            """"contextualModel":{"gamma":1,"actionProbabilityFloor":0,"defaultAllocationScore":0,
            "coefficients":{"a":{"intercept":0,"categorical":[$categorical]}}}"""
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertEquals(1.0 / 5_000, decide(policy(model, allocations), mapOf("u" to "x", "n" to 1.0 / 3)).matched().probability!!, 1e-9)
        }
    }

    @Test
    fun `an entity uses its own weights, then those of the policy, then equal ones`() {
        val entity = """"entityConfig":{"entityKeys":["product"],"resolutionMode":"bundle"}"""
        val state = """{"p":{"_global":{"weights":[1,0]},"entities":{"shoe":{"weights":[0,1]},"hat":{"weights":[1,2,3]}}}}"""

        fun choose(
            product: String,
            state: String,
        ) = decide(policy(entity), mapOf("u" to "user-1", "product" to product), state).matched()
        assertEquals("b", choose("shoe", state).allocationName)
        assertEquals("shoe", choose("shoe", state).entityId)
        assertEquals("a", choose("sock", state).allocationName)
        assertEquals("a", choose("hat", state).allocationName)
        assertEquals(1.0, choose("hat", state).probability)
        assertEquals(0.5, choose("shoe", "{}").probability)
        assertNull(decide(policy(entity), mapOf("u" to "user-1"), state).matched().policyId)
    }

    @Test
    fun `an edge result that points nowhere still matches the policy`() {
        val edge = policy(""""entityConfig":{"entityKeys":["product"],"resolutionMode":"edge"}""")
        val context = mapOf("u" to "user-1", "product" to "shoe")

        fun decide(index: Int?) =
            decide(
                edge, context,
                edgeResults = if (index ==
                    null
                ) {
                    emptyMap()
                } else {
                    mapOf("p" to EdgeResult(index, "shoe"))
                },
            )
        assertEquals("b", decide(1).assignments["key"])
        for (index in listOf(-1, 2, Int.MAX_VALUE)) {
            assertEquals("off", decide(index).assignments["key"])
            assertEquals("p", decide(index).matched().policyId)
            assertNull(decide(index).matched().allocationName)
        }
        assertEquals(DecisionReason.DEFAULT, decide(null).metadata.reason)
    }

    @Test
    fun `dynamic allocations from the edge have the same limit as others`() {
        val dynamic =
            policy(""""entityConfig":{"entityKeys":["product"],"resolutionMode":"edge","dynamicAllocations":{"countKey":"n"}}""")
        for ((index, name) in mapOf(-1 to null, 0 to "0", 9_999 to "9999", 10_000 to null)) {
            val result = decide(dynamic, mapOf("u" to "user-1"), edgeResults = mapOf("p" to EdgeResult(index, "shoe")))
            assertEquals(name, result.matched().allocationName)
        }
    }

    private fun DecisionResult.matched(): LayerResolution = metadata.layers.single()

    private fun policy(
        extra: String,
        allocations: String = TWO_ALLOCATIONS,
    ) = """{"id":"p","state":"running","kind":"adaptive","conditions":[],"allocations":[$allocations],$extra}"""

    private fun decide(
        policy: String,
        context: Map<String, Any?>,
        entityState: String = "{}",
        edgeResults: Map<String, EdgeResult> = emptyMap(),
    ): DecisionResult {
        val bundle =
            """{"version":"1","hashing":{"unitKey":"u","bucketCount":10},"entityState":$entityState,
            "parameters":[{"key":"key","layerId":"l","default":"off"}],"layers":[{"id":"l","policies":[$policy]}]}"""
        return Evaluation.evaluate(BundleParser.parse(bundle), context, edgeResults).decide("d", "t", mapOf("key" to null))
    }

    private companion object {
        const val TWO_ALLOCATIONS =
            """{"name":"a","bucketRange":[0,4],"overrides":{"key":"a"}},{"name":"b","bucketRange":[5,9],"overrides":{"key":"b"}}"""
    }
}
