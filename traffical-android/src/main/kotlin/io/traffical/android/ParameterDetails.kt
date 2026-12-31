package io.traffical.android

import io.traffical.core.DecisionReason
import io.traffical.core.DecisionResult
import io.traffical.core.LayerResolution

/** The value of one parameter, and how it came about. */
public class ParameterDetails<out T> internal constructor(
    public val key: String,
    public val value: T,
    public val reason: DecisionReason,
    /**
     * Why [value] is the caller's default although a config is loaded. `null` if it is not, or if the
     * parameter has no value in the config, which is not an error.
     */
    public val error: ParameterError?,
    /** What the layer that owns the parameter resolved to: policy, allocation, probability. */
    public val layer: LayerResolution?,
    /** Pass it to [TrafficalClient.trackExposure] if you turned off exposures on evaluation. */
    public val decision: DecisionResult?,
) {
    override fun toString(): String = "ParameterDetails(key=$key, value=$value, reason=${reason.wireName}, error=$error)"
}

public enum class ParameterError {
    /** The config does not have the parameter. */
    NOT_FOUND,

    /** The parameter has a value of another type, or a number that does not fit. */
    TYPE_MISMATCH,

    /** Resolution failed. See [TrafficalClientOptions.Builder.onError]. */
    GENERAL,
}
