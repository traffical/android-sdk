package io.traffical.spec

import io.traffical.core.DecisionResult
import io.traffical.core.internal.json.JsonReader

/** One fixture case, ready to run. [run] throws an [AssertionError] if the SDK disagrees. */
class SpecCase(
    val file: String,
    val name: String,
    val run: () -> Unit,
) {
    override fun toString(): String = "$file / $name"
}

/** Whatever is being checked against the vectors: the bare engine, or a whole client. */
interface SpecSubject {
    fun decide(request: SpecRequest): DecisionResult
}

class SpecRequest(
    val bundleJson: String,
    val context: JsonObject,
    val defaults: JsonObject,
    /** Precomputed picks for edge policies: policy ID to (allocation index, entity ID). */
    val edgeResults: Map<String, Pair<Int, String>>,
) {
    /**
     * Why a client cannot run this case, or `null` if it can: it fetches no edge results, and it
     * always has a unit, because it fills in the anonymous ID.
     */
    fun reasonToSkipForClients(): String? {
        if (edgeResults.isNotEmpty()) return "the client does not resolve policies at the edge"
        val hashing = JsonReader.parse(bundleJson).asObject()["hashing"].asObject()
        return if (context[hashing["unitKey"]] == null) "the client always has a unit" else null
    }
}
