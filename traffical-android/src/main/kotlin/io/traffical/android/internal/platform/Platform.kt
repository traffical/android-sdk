package io.traffical.android.internal.platform

import android.app.Application
import android.content.Context
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.traffical.android.DeviceInfoProvider
import io.traffical.android.LifecycleProvider
import io.traffical.android.LogLevel
import io.traffical.android.TrafficalLogger
import io.traffical.android.internal.Clock
import io.traffical.android.internal.HttpResponse
import io.traffical.android.internal.HttpTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor

/** Everything the client needs from the outside. Tests replace all of it. */
internal class Platform(
    val transport: HttpTransport,
    val clock: Clock,
    val lifecycle: LifecycleProvider,
    val network: NetworkMonitor,
    val deviceInfo: DeviceInfoProvider,
    val logger: TrafficalLogger,
    /** Must allow blocking and run several things at once. */
    val dispatcher: CoroutineDispatcher,
    /** Where results go that the app gets through a callback. */
    val mainExecutor: Executor,
    val storage: Storage,
)

/** Where files go. Finding out can block. */
internal interface Storage {
    /** Included in backups, so it moves to the user's next device. */
    fun backedUpDirectory(): File

    fun privateDirectory(): File

    /** Empty in the main process. Otherwise a name that is safe to use in a file name. */
    fun processSuffix(): String
}

internal fun androidPlatform(context: Context): Platform {
    // Missing while the application is still being attached, for example in a content provider.
    val appContext = context.applicationContext ?: context
    val handler = Handler(Looper.getMainLooper())
    return Platform(
        transport = UrlConnectionTransport(Dispatchers.IO, ::withThreadStatsTag),
        clock = SystemClocks,
        lifecycle = ActivityLifecycleProvider.from(appContext),
        network = AndroidNetworkMonitor(appContext),
        deviceInfo = DefaultDeviceInfoProvider(appContext),
        logger = LogcatLogger,
        dispatcher = Dispatchers.IO,
        mainExecutor = { handler.post(it) },
        storage = AndroidStorage(appContext),
    )
}

/** Lets apps find our traffic in their network statistics. Strict mode complains about sockets without a tag. */
private fun withThreadStatsTag(exchange: () -> HttpResponse): HttpResponse {
    val previous = TrafficStats.getThreadStatsTag()
    TrafficStats.setThreadStatsTag(THREAD_STATS_TAG)
    return try {
        exchange()
    } finally {
        // The thread is shared with the app.
        TrafficStats.setThreadStatsTag(previous)
    }
}

private const val THREAD_STATS_TAG = 0x7AFF1CA1

private object SystemClocks : Clock {
    override fun nowMs(): Long = System.currentTimeMillis()

    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
}

private object LogcatLogger : TrafficalLogger {
    private const val TAG = "Traffical"

    override fun log(
        level: LogLevel,
        message: String,
        error: Throwable?,
    ) {
        when (level) {
            LogLevel.DEBUG -> Log.d(TAG, message, error)
            LogLevel.INFO -> Log.i(TAG, message, error)
            LogLevel.WARN -> Log.w(TAG, message, error)
            LogLevel.ERROR, LogLevel.NONE -> Log.e(TAG, message, error)
        }
    }
}

private class AndroidStorage(
    private val context: Context,
) : Storage {
    override fun backedUpDirectory(): File = File(context.filesDir, DIRECTORY)

    override fun privateDirectory(): File = File(context.noBackupFilesDir, DIRECTORY)

    override fun processSuffix(): String {
        val name = processName()
        return if (name.isEmpty() || name == context.packageName) "" else "-" + name.replace(UNSAFE_CHARACTERS, "_")
    }

    private fun processName(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) return Application.getProcessName()
        return try {
            File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
        } catch (_: IOException) {
            ""
        }
    }

    private companion object {
        const val DIRECTORY = "traffical"
        val UNSAFE_CHARACTERS = Regex("[^A-Za-z0-9.]")
    }
}
