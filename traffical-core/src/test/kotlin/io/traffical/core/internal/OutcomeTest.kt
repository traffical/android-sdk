package io.traffical.core.internal

import io.traffical.core.internal.bundle.BundleParser
import io.traffical.core.internal.engine.Evaluation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** What the client needs to recognize a decision that it has reported before. */
class OutcomeTest {
    private val bundle =
        BundleParser.parse(
            """
            {"version": "1", "hashing": {"unitKey": "u", "bucketCount": 10},
             "parameters": [
               {"key": "a", "layerId": "by_unit", "default": 0}, {"key": "b", "layerId": "by_plan", "default": 0},
               {"key": "c", "layerId": "by_store", "default": 0}, {"key": "d", "layerId": "by_product", "default": 0},
               {"key": "e", "layerId": "by_price", "default": 0}],
             "layers": [
               {"id": "by_unit", "policies": [{"id": "p1", "state": "running", "kind": "static", "conditions": [], "allocations": [
                 {"name": "x", "bucketRange": [0, 4], "overrides": {}}, {"name": "y", "bucketRange": [5, 9], "overrides": {}}]}]},
               {"id": "by_plan", "policies": [
                 {"id": "p2", "state": "running", "kind": "static", "conditions": [{"field": "plan", "op": "eq", "value": "pro"}], "allocations": [$ALL]},
                 {"id": "p3", "state": "running", "kind": "static", "conditions": [], "allocations": [$ALL]}]},
               {"id": "by_store", "unitKey": "store", "policies": [
                 {"id": "p4", "state": "running", "kind": "static", "conditions": [], "allocations": [$ALL]}]},
               {"id": "by_product", "policies": [
                 {"id": "p5", "state": "running", "kind": "adaptive", "conditions": [], "allocations": [$ALL],
                  "entityConfig": {"entityKeys": ["product"], "resolutionMode": "bundle"}}]},
               {"id": "by_price", "policies": [
                 {"id": "p6", "state": "running", "kind": "adaptive", "conditions": [], "contextLogging": {"allowedFields": ["country"]},
                  "contextualModel": {"gamma": 1, "actionProbabilityFloor": 0.05, "defaultAllocationScore": 0, "generatedAt": "v1", "coefficients": {
                    "x": {"intercept": 0, "numeric": [{"key": "price", "coef": 0.001, "missing": 0}], "categorical": []}}},
                  "allocations": [
                    {"name": "x", "bucketRange": [0, 4], "overrides": {}}, {"name": "y", "bucketRange": [5, 9], "overrides": {}}]}]}]}
            """,
        )
    private val context = mapOf("u" to "user-1", "plan" to "pro", "store" to "s1", "product" to "shoe", "price" to 1.0)

    private fun evaluate(vararg changes: Pair<String, Any?>) = Evaluation.evaluate(bundle, context + changes)

    private fun rowsOf(evaluation: Evaluation) = evaluation.decide("d", "t", emptyMap()).metadata.layers

    @Test
    fun `the hash tells apart who got which allocation, and nothing else`() {
        val hash = evaluate().allocationsHash
        assertEquals(hash, evaluate("price" to 2.0, "country" to "DE").allocationsHash)
        // The unit is not part of it, but here it gets another allocation.
        val otherUnit = (2..20).map { evaluate("u" to "user-$it") }
        assertEquals(setOf(true, false), otherUnit.map { rowsOf(it)[0].allocationName == rowsOf(evaluate())[0].allocationName }.toSet())
        for (other in otherUnit) {
            val isSame = rowsOf(other).map { it.allocationName } == rowsOf(evaluate()).map { it.allocationName }
            assertEquals(isSame, hash == other.allocationsHash)
        }
        // The same allocation of another policy, another store, and another product.
        assertNotEquals(hash, evaluate("plan" to "free").allocationsHash)
        assertNotEquals(hash, evaluate("store" to "s2").allocationsHash)
        assertNotEquals(hash, evaluate("product" to "hat").allocationsHash)
    }

    @Test
    fun `an observation has the probability and what the policy logs, for the policies that were asked for`() {
        fun observation(
            key: String,
            vararg changes: Pair<String, Any?>,
        ) = evaluate(*changes).let { it.observation(it.decide("d", "t", mapOf(key to null))) }

        for (static in listOf("a", "b", "c")) assertEquals(emptyList<Any?>(), observation(static, "country" to "DE"))
        assertEquals(listOf(1.0, null, emptyMap<String, Any?>()), observation("d", "country" to "DE", "price" to 7.0))
        assertEquals(observation("e", "scroll" to 1.0), observation("e"))
        // The price is not logged, but it changes the probability.
        assertNotEquals(observation("e", "price" to 7.0), observation("e"))
        assertNotEquals(observation("e", "country" to "DE"), observation("e"))
        assertEquals("v1", observation("e")[1])
    }

    @Test
    fun `decisions share the rows of layers they are not about`() {
        val evaluation = evaluate()
        val a = evaluation.decide("d1", "t", mapOf("a" to null)).metadata.layers
        val b = evaluation.decide("d2", "t", mapOf("b" to null)).metadata.layers
        assertSame(a[2], b[2])
        assertEquals(listOf(false, true, true, true, true), a.map { it.attributionOnly })
        assertEquals(listOf(true, false, true, true, true), b.map { it.attributionOnly })
    }

    private companion object {
        const val ALL = """{"name": "all", "bucketRange": [0, 9], "overrides": {}}"""
    }
}
