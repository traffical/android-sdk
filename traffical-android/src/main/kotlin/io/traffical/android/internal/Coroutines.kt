package io.traffical.android.internal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Returns `null` if the awaited work was cancelled, which happens when the client is closed.
 *
 * `await` would throw a `CancellationException` then. That one silently ends the coroutine of the
 * app that waits here, although nobody cancelled it.
 */
internal suspend fun <T : Any> Deferred<T>.awaitUnlessCancelled(): T? =
    try {
        await()
    } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        null
    }
