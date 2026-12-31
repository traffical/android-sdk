package io.traffical.core.spec

import io.traffical.core.DecisionResult
import io.traffical.core.internal.bundle.BundleParser
import io.traffical.core.internal.bundle.BundleRejectedException
import io.traffical.core.internal.engine.EdgeResult
import io.traffical.core.internal.engine.Evaluation
import io.traffical.core.internal.event.EventFactory
import io.traffical.core.internal.event.EventSource
import io.traffical.core.internal.event.Exposures
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonWriter
import io.traffical.core.internal.number.Numbers
import io.traffical.spec.EventSpec
import io.traffical.spec.HostileSpec
import io.traffical.spec.ResolutionSpec
import io.traffical.spec.SpecCase
import io.traffical.spec.SpecRequest
import io.traffical.spec.SpecSubject
import io.traffical.spec.asObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

/** Every sdk-spec vector against the bare engine, one test per case. */
class SpecConformanceTest {
    @Test
    fun `every fixture file is covered`() {
        assertEquals(emptyList<String>(), ResolutionSpec.unreadFixtures())
    }

    @TestFactory
    fun resolution() = tests(ResolutionSpec(Engine).cases())

    @TestFactory
    fun `hostile bundles`() =
        tests(
            HostileSpec.bundleCases { json ->
                try {
                    Engine.decide(SpecRequest(json, HostileSpec.context, HostileSpec.defaults, emptyMap()))
                } catch (_: BundleRejectedException) {
                    null
                }
            },
        )

    @TestFactory
    fun `refresh hints`() = tests(HostileSpec.refreshHintCases { Numbers.refreshHintMs(it) })

    @TestFactory
    fun `dynamic allocation counts`() = tests(HostileSpec.dynamicCountCases { Numbers.dynamicAllocationCount(it) })

    @TestFactory
    fun `event schema`() = tests(EventSpec.schemaCases())

    @TestFactory
    fun `exposure shape`() =
        tests(
            EventSpec.exposureCases { decision, alreadyExposed ->
                val seen = alreadyExposed.mapTo(HashSet()) { Exposures.key(decision.metadata.unitKeyValue, it) }
                val layers = Exposures.newlyExposed(decision) { seen.add(it) }
                if (layers.isEmpty()) {
                    emptyList()
                } else {
                    val event = EventFactory(source).exposure("exp_1", "2026-01-01T00:00:00.000Z", decision, layers)
                    listOf(JsonReader.parse(JsonWriter.write(event)).asObject())
                }
            },
        )

    private fun tests(cases: List<SpecCase>): List<DynamicTest> = cases.map { DynamicTest.dynamicTest(it.toString()) { it.run() } }

    private object Engine : SpecSubject {
        override fun decide(request: SpecRequest): DecisionResult =
            Evaluation
                .evaluate(
                    BundleParser.parse(request.bundleJson),
                    request.context,
                    request.edgeResults.mapValues { (_, pick) -> EdgeResult(pick.first, pick.second) },
                ).decide("dec_1", "2026-01-01T00:00:00.000Z", request.defaults)
    }

    private companion object {
        val source = EventSource("org_test", "proj_test", "production", "android", "0.0.0")
    }
}
