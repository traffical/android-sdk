package io.traffical.android

import io.traffical.android.internal.StoredFile
import io.traffical.android.internal.config.ConfigCache
import io.traffical.android.internal.config.StoredConfig
import io.traffical.core.DecisionMetadata
import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonWriter
import io.traffical.spec.EventSpec
import io.traffical.spec.HostileSpec
import io.traffical.spec.ResolutionSpec
import io.traffical.spec.SpecCase
import io.traffical.spec.SpecRequest
import io.traffical.spec.SpecSubject
import io.traffical.spec.asObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The sdk-spec vectors through the public client, once for each way a config can reach it.
 *
 * The engine alone passes them in `traffical-core`. This finds what the client adds on the way:
 * merged context, caching, storage.
 */
@RunWith(Parameterized::class)
class ClientSpecTest(
    private val case: SpecCase,
    @Suppress("unused") private val name: String,
) {
    @Test
    fun conforms() = case.run()

    private class Client(
        private val source: ConfigSource,
    ) : SpecSubject {
        override fun decide(request: SpecRequest): DecisionResult {
            val reasonToSkip = request.reasonToSkipForClients()
            assumeTrue(reasonToSkip, reasonToSkip == null)
            return decide(request.bundleJson, request.context, request.defaults)
        }

        fun decide(
            bundle: String,
            context: Map<String, Any?>,
            defaults: Map<String, Any?>,
        ): DecisionResult {
            lateinit var result: DecisionResult
            clientTest {
                server.config = null
                when (source) {
                    ConfigSource.NETWORK -> server.config = bundle
                    ConfigSource.CACHE -> storeConfig(bundle)
                    else -> Unit
                }
                val client = client { if (source == ConfigSource.LOCAL) localConfig = bundle }
                if (source == ConfigSource.NETWORK) client.initialize()
                settle()
                val first = client.decide(context, defaults)
                result = client.decide(context, defaults)
                if (first.metadata.reason != DecisionReason.NO_BUNDLE) {
                    assertEquals(source, client.state.value.source)
                    assertEquals("the decision is not cached", first.decisionId, result.decisionId)
                }
                if (client.state.value.hasConfig) {
                    for ((key, value) in result.assignments) assertEquals(key, value, client.read(key, context))
                }
            }
            return result
        }

        /** Whatever a typed getter returns for the parameter. */
        private fun TrafficalClient.read(
            key: String,
            context: Map<String, Any?>,
        ): Any? =
            when (val value = decide(context, mapOf(key to null)).assignments[key]) {
                is String -> getString(key, "", context)
                is Boolean -> getBoolean(key, !value, context)
                is Double -> getDouble(key, value + 1, context)
                is Map<*, *> -> getJsonObject(key, emptyMap(), context)
                is List<*> -> getJsonArray(key, emptyList(), context)
                else -> value
            }

        private suspend fun TestEnvironment.storeConfig(bundle: String) {
            // Only the client knows the path, so let one create it.
            server.config = TestBundle.json()
            val client = client()
            client.initialize()
            client.closeAndFlush()
            server.config = null
            ConfigCache(StoredFile { file("config")!! }).write(StoredConfig(bundle, "\"etag\""))
        }
    }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{1}")
        fun cases(): List<Array<Any>> {
            val sources = listOf(ConfigSource.LOCAL, ConfigSource.CACHE, ConfigSource.NETWORK)
            val resolution =
                sources.flatMap { source ->
                    val client = Client(source)
                    named(source.name, ResolutionSpec(client).cases()) +
                        named("$source hostile", hostileCases(client))
                }
            return resolution + named("events", exposureCases())
        }

        private fun hostileCases(client: Client): List<SpecCase> =
            HostileSpec.bundleCases { bundle ->
                client.decide(bundle, HostileSpec.context, HostileSpec.defaults).takeIf { it.metadata.reason != DecisionReason.NO_BUNDLE }
            }

        private fun exposureCases(): List<SpecCase> =
            EventSpec.exposureCases { decision, alreadyExposed ->
                lateinit var events: List<Map<String, Any?>>
                clientTest {
                    val client = client()
                    client.initialize()
                    for (layer in alreadyExposed) client.trackExposure(decision.withLayers(listOf(layer)))
                    client.flushEvents()
                    server.events.clear()
                    client.trackExposure(decision)
                    client.flushEvents()
                    events = server.events("exposure")
                }
                events.map { JsonReader.parse(JsonWriter.write(it)).asObject() }
            }

        private fun DecisionResult.withLayers(layers: List<LayerResolution>) =
            DecisionResult(
                decisionId,
                assignments,
                DecisionMetadata(
                    timestamp = metadata.timestamp,
                    unitKeyValue = metadata.unitKeyValue,
                    layers = layers,
                    filteredContext = metadata.filteredContext,
                    configVersion = metadata.configVersion,
                    reason = metadata.reason,
                ),
            )

        private fun named(
            prefix: String,
            cases: List<SpecCase>,
        ): List<Array<Any>> = cases.map { arrayOf(it, "$prefix: $it") }
    }
}
