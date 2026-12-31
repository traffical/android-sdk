package io.traffical.android

/** Counts of everything a [TrafficalClient] contained or dropped since it was created. */
public class TrafficalDiagnostics internal constructor(
    /** Reads that failed and returned defaults. */
    public val resolutionErrors: Int,
    /** Fetched, cached or local configs that were not usable. */
    public val rejectedBundles: Int,
    /** Failures outside of resolution: network, storage, callbacks of the app. */
    public val sideEffectErrors: Int,
    /** Events that will never be sent: the queue was full, or the server refused them. */
    public val droppedEvents: Int,
    /** Events that wait to be sent. */
    public val queuedEvents: Int,
    /** The most recent error, as `tag: message`. */
    public val lastError: String?,
) {
    override fun toString(): String =
        "TrafficalDiagnostics(resolutionErrors=$resolutionErrors, rejectedBundles=$rejectedBundles, " +
            "sideEffectErrors=$sideEffectErrors, droppedEvents=$droppedEvents, queuedEvents=$queuedEvents, lastError=$lastError)"
}
