package io.traffical.android.internal

import io.traffical.android.ErrorListener
import io.traffical.android.LogLevel
import io.traffical.android.TrafficalLogger
import io.traffical.core.internal.isContainable
import java.util.concurrent.atomic.AtomicInteger

/** Keeps failures inside the SDK, counts them, and tells the app about them. See [isContainable]. */
internal class ErrorReporter(
    private val logger: TrafficalLogger,
    private val listener: ErrorListener?,
    /** Runs a callback of the app off the calling thread. */
    private val runCallback: (() -> Unit) -> Unit,
) {
    val resolutionErrors = AtomicInteger()
    val rejectedBundles = AtomicInteger()
    val sideEffectErrors = AtomicInteger()

    @Volatile
    var lastError: String? = null
        private set

    private val reported = BoundedCache<String, Unit>(MAX_REPORTED)

    /** Set while the listener runs. What fails there is not reported to it again, or it might never end. */
    private val isListening = ThreadLocal<Boolean>()

    /** Runs [block], or returns [fallback] of its error if it fails. */
    inline fun <T> contain(
        tag: String,
        counter: AtomicInteger = sideEffectErrors,
        fallback: (Throwable) -> T,
        block: () -> T,
    ): T =
        try {
            block()
        } catch (e: Throwable) {
            if (!isContainable(e)) throw e
            report(tag, e, counter)
            fallback(e)
        }

    inline fun contain(
        tag: String,
        block: () -> Unit,
    ) = contain(tag, sideEffectErrors, { }, block)

    /** Counts every error. Logs and forwards each distinct one once. */
    fun report(
        tag: String,
        error: Throwable,
        counter: AtomicInteger = sideEffectErrors,
    ) {
        counter.incrementAndGet()
        // The error comes from anywhere, so even its message can throw.
        val message =
            try {
                error.message ?: error.javaClass.simpleName
            } catch (e: Throwable) {
                if (!isContainable(e)) throw e
                error.javaClass.simpleName
            }
        val text = "$tag: $message"
        lastError = text
        if (reported.put(text, Unit) != null) return
        log(LogLevel.WARN, text, error)
        if (listener != null && isListening.get() != true) runCallback { notify(listener, tag, error) }
    }

    private fun notify(
        listener: ErrorListener,
        tag: String,
        error: Throwable,
    ) {
        isListening.set(true)
        try {
            contain("callback") { listener.onError(tag, error) }
        } finally {
            isListening.remove()
        }
    }

    /** For mistakes in the app that would otherwise be logged on every frame. */
    fun warnOnce(message: String) {
        if (reported.put(message, Unit) == null) log(LogLevel.WARN, message)
    }

    /** For things worth knowing that are not failures. */
    fun log(
        level: LogLevel,
        message: String,
        error: Throwable? = null,
    ) {
        try {
            logger.log(level, message, error)
        } catch (e: Throwable) {
            // A logger that throws must not turn a log message into a failure.
            if (!isContainable(e)) throw e
        }
    }

    private companion object {
        const val MAX_REPORTED = 256
    }
}

/** Passes on the messages that have at least [minimum]. */
internal class LevelFilter(
    private val minimum: LogLevel,
    private val target: TrafficalLogger,
) : TrafficalLogger {
    override fun log(
        level: LogLevel,
        message: String,
        error: Throwable?,
    ) {
        if (level >= minimum) target.log(level, message, error)
    }
}
