package io.traffical.android.internal.platform

import android.app.Activity
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import io.traffical.android.LifecycleProvider
import java.util.Collections
import java.util.WeakHashMap

/**
 * Derives foreground and background from the started activities of this process.
 *
 * When one activity opens another, or the screen rotates, there is a moment without any started
 * activity. A short delay keeps that from counting as a visit to the background.
 */
internal class ActivityLifecycleProvider(
    private val application: Application,
) : LifecycleProvider {
    private val handler = Handler(Looper.getMainLooper())
    private val started = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())

    /** `null` until an activity was seen. */
    @Volatile
    private var observed: Boolean? = null

    @Volatile
    private var listener: LifecycleProvider.Listener? = null

    override val isInForeground: Boolean get() = observed ?: isProcessVisible()

    override fun setListener(listener: LifecycleProvider.Listener?) {
        application.unregisterActivityLifecycleCallbacks(callbacks)
        this.listener = listener
        if (listener != null) application.registerActivityLifecycleCallbacks(callbacks)
    }

    /** For a client that is created while activities are running already: it did not see them start. */
    private fun isProcessVisible(): Boolean {
        val state = RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(state)
        return state.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
            state.importance == RunningAppProcessInfo.IMPORTANCE_VISIBLE
    }

    private val reportBackground =
        Runnable {
            if (started.isEmpty()) {
                observed = false
                listener?.onBackground()
            }
        }

    /** All of these are called on the main thread. */
    private val callbacks =
        object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) = onVisible(activity)

            /** It can have started before the client was created. */
            override fun onActivityResumed(activity: Activity) = onVisible(activity)

            private fun onVisible(activity: Activity) {
                handler.removeCallbacks(reportBackground)
                started.add(activity)
                if (observed != true) {
                    observed = true
                    listener?.onForeground()
                }
            }

            override fun onActivityStopped(activity: Activity) {
                started.remove(activity)
                if (started.isEmpty()) {
                    handler.removeCallbacks(reportBackground)
                    handler.postDelayed(reportBackground, BACKGROUND_DELAY_MS)
                }
            }

            override fun onActivityCreated(
                activity: Activity,
                savedInstanceState: Bundle?,
            ) = Unit

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivitySaveInstanceState(
                activity: Activity,
                outState: Bundle,
            ) = Unit

            override fun onActivityDestroyed(activity: Activity) = Unit
        }

    companion object {
        private const val BACKGROUND_DELAY_MS = 700L

        fun from(context: Context): LifecycleProvider =
            (context.applicationContext as? Application)?.let(::ActivityLifecycleProvider) ?: AlwaysForeground
    }
}

/** For the rare context that has no application, such as in some test setups. */
private object AlwaysForeground : LifecycleProvider {
    override val isInForeground: Boolean get() = true

    override fun setListener(listener: LifecycleProvider.Listener?) = Unit
}
