package io.traffical.android

/** What a [TrafficalClient] is working with right now. */
public class TrafficalState internal constructor(
    public val status: Status,
    /** Where the current config came from. */
    public val source: ConfigSource,
    /** Version of the current config, or `null` if there is none. */
    public val configVersion: String?,
) {
    public enum class Status {
        /** No config yet. Every read returns the caller's defaults. */
        NOT_READY,

        /** A config is loaded, and the last refresh, if there was one, succeeded. */
        READY,

        /** A config is loaded, but the last refresh failed. */
        STALE,

        /** No config is loaded, and the last refresh failed. The client keeps trying. */
        ERROR,

        /** The client was closed. Reads keep working on the last config. Events are dropped. */
        CLOSED,
    }

    /** `true` if a config is loaded. */
    public val hasConfig: Boolean get() = source != ConfigSource.NONE

    override fun equals(other: Any?): Boolean =
        other is TrafficalState && status == other.status && source == other.source && configVersion == other.configVersion

    override fun hashCode(): Int = (status.hashCode() * 31 + source.hashCode()) * 31 + configVersion.hashCode()

    override fun toString(): String = "TrafficalState(status=$status, source=$source, configVersion=$configVersion)"
}

public enum class ConfigSource {
    NONE,

    /** The last config that was fetched, read from disk. */
    CACHE,

    /** [TrafficalClientOptions.localConfig]. */
    LOCAL,

    NETWORK,
}
