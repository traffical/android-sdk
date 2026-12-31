package io.traffical.sample

import android.app.Application
import io.traffical.android.LogLevel
import io.traffical.android.TrafficalClient
import io.traffical.android.TrafficalClientOptions

class SampleApplication : Application() {
    /** One client for the whole app, for as long as the process lives. */
    val traffical: TrafficalClient by lazy {
        val options =
            TrafficalClientOptions(
                orgId = BuildConfig.ORG_ID,
                projectId = BuildConfig.PROJECT_ID,
                env = BuildConfig.ENV,
                apiKey = BuildConfig.API_KEY,
            ) {
                // Used until the first config has arrived. Small enough to read here. A large one
                // belongs on another thread.
                localConfig = assets.open("traffical-config.json").use { it.readBytes().decodeToString() }
                logLevel = LogLevel.DEBUG
            }
        TrafficalClient(this, options)
    }

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.API_KEY.isNotEmpty()) traffical.initializeAsync()
    }
}
