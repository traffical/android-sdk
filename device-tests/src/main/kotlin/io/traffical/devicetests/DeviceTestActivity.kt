package io.traffical.devicetests

import android.app.Activity
import android.os.Bundle
import android.util.Log
import kotlin.concurrent.thread

/** Runs one suite and logs the result, for `scripts/device-tests.sh` to read. */
class DeviceTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val suites = DeviceSuites(applicationContext)
        val name = intent.getStringExtra("suite") ?: "vectors"
        if (name == "main-thread") return report(suites, name)
        thread { report(suites, name) }
    }

    /** The log keeps the results of earlier runs, so the script gives every run a name. */
    private fun report(
        suites: DeviceSuites,
        name: String,
    ) {
        val problems =
            try {
                suites.run(name)
            } catch (e: Throwable) {
                listOf(Log.getStackTraceString(e))
            }
        val run = intent.getStringExtra("run")
        for (problem in problems) Log.e(TAG, "$run $problem")
        Log.i(TAG, if (problems.isEmpty()) "$run PASSED" else "$run FAILED")
    }

    private companion object {
        const val TAG = "TrafficalTest"
    }
}
