package io.traffical.android

import android.app.Activity
import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import io.traffical.android.internal.fromOrgJson
import io.traffical.android.internal.platform.ActivityLifecycleProvider
import io.traffical.android.internal.platform.AndroidNetworkMonitor
import io.traffical.android.internal.platform.DefaultDeviceInfoProvider
import io.traffical.android.internal.platform.androidPlatform
import io.traffical.core.internal.json.JsonValues
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The adapters to Android, on the oldest version Robolectric knows and on the newest. The instrumented tests cover API 21. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Config.OLDEST_SDK, Build.VERSION_CODES.P, Config.NEWEST_SDK])
class AndroidPlatformTest {
    private val application = ApplicationProvider.getApplicationContext<Application>()
    private val changes = ArrayList<String>()
    private val listener =
        object : LifecycleProvider.Listener {
            override fun onForeground() {
                changes += "foreground"
            }

            override fun onBackground() {
                changes += "background"
            }
        }

    private fun passTime(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun start(): ActivityController<Activity> = Robolectric.buildActivity(Activity::class.java).setup()

    @Test
    fun `follows the activities of the app`() {
        val provider = ActivityLifecycleProvider(application)
        provider.setListener(listener)
        val first = start()
        assertTrue(provider.isInForeground)
        // Opening another activity: the new one starts before the old one stops.
        val second = start()
        first.pause().stop()
        passTime(5_000)
        assertEquals(listOf("foreground"), changes)
        second.pause().stop()
        assertTrue(provider.isInForeground)
        passTime(5_000)
        assertEquals(false, provider.isInForeground)
        assertEquals(listOf("foreground", "background"), changes)
        first.restart().start()
        assertEquals(listOf("foreground", "background", "foreground"), changes)
    }

    @Test
    fun `a rotation is not a visit to the background`() {
        ActivityLifecycleProvider(application).setListener(listener)
        val activity = start()
        activity.pause().stop()
        passTime(300)
        activity.restart().start()
        passTime(5_000)
        assertEquals(listOf("foreground"), changes)
    }

    @Test
    fun `an activity that was started before counts when it stops`() {
        val activity = start()
        ActivityLifecycleProvider(application).setListener(listener)
        activity.pause().stop()
        passTime(5_000)
        assertEquals(listOf("background"), changes)
    }

    @Test
    fun `reports nothing after the listener was removed`() {
        val provider = ActivityLifecycleProvider(application)
        provider.setListener(listener)
        val activity = start()
        activity.pause().stop()
        provider.setListener(null)
        passTime(5_000)
        assertEquals(listOf("foreground"), changes)
    }

    @Test
    fun `provides the device attributes`() {
        Locale.setDefault(Locale.forLanguageTag("de-AT"))
        val packageInfo: PackageInfo = shadowOf(application.packageManager).getInternalMutablePackageInfo(application.packageName)
        packageInfo.versionName = "2.4.0"
        @Suppress("DEPRECATION")
        packageInfo.versionCode = 42
        val info = DefaultDeviceInfoProvider(application).deviceInfo()
        assertEquals("android", info["\$os"])
        assertEquals("android", info["osName"])
        assertEquals(Build.VERSION.RELEASE, info["\$os_version"])
        assertEquals("mobile", info["\$device_type"])
        assertEquals("de-AT", info["\$locale"])
        assertEquals("2.4.0", info["\$app_version"])
        assertEquals("2.4.0", info["appVersion"])
        val normalized = JsonValues.normalizeMap(info)
        assertEquals(info.keys, normalized.keys)
        assertEquals(42.0, normalized["appBuildNumber"])
        assertTrue(normalized["screenWidth"] as Double > 0)
    }

    @Test
    @Config(qualifiers = "sw720dp")
    fun `knows tablets`() {
        assertEquals("tablet", DefaultDeviceInfoProvider(application).deviceInfo()["\$device_type"])
    }

    @Test
    fun `knows televisions`() {
        shadowOf(application.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager)
            .setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        assertEquals("desktop", DefaultDeviceInfoProvider(application).deviceInfo()["\$device_type"])
    }

    @Test
    fun `the network monitor registers and unregisters`() {
        val manager = shadowOf(application.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager)
        val monitor = AndroidNetworkMonitor(application)
        monitor.start { }
        assertEquals(1, manager.networkCallbacks.size)
        monitor.stop()
        monitor.stop()
        assertEquals(0, manager.networkCallbacks.size)
    }

    @Test
    fun `keeps the anonymous ID where backups find it, and nothing else`() {
        val storage = androidPlatform(application).storage
        assertTrue(storage.backedUpDirectory().path.startsWith(application.filesDir.path))
        assertTrue(storage.privateDirectory().path.startsWith(application.noBackupFilesDir.path))
        assertEquals("", storage.processSuffix().takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.P }.orEmpty())
    }

    @Test
    fun `takes the JSON types of Android`() {
        val json = JSONObject("""{"a":[1,{"b":null}],"c":"x"}""")
        val expected = mapOf("a" to listOf(1.0, mapOf("b" to null)), "c" to "x")
        assertEquals(mapOf("o" to expected), JsonValues.normalizeMap(mapOf("o" to json), ::fromOrgJson))
        assertEquals(mapOf("o" to listOf(true)), JsonValues.normalizeMap(mapOf("o" to JSONArray("[true]")), ::fromOrgJson))
        assertEquals(mapOf("o" to null), JsonValues.normalizeMap(mapOf("o" to JSONObject.NULL), ::fromOrgJson))
        val cyclic = JSONObject()
        cyclic.put("self", cyclic)
        assertEquals(emptyMap<String, Any?>(), JsonValues.normalizeMap(mapOf("o" to cyclic), ::fromOrgJson))
    }

    @Test
    fun `a client works on a real context`() {
        val client =
            TrafficalClient(
                application,
                TrafficalClientOptions("org_test", "proj_test", "production", "traffical_pk_test") {
                    localConfig = TestBundle.json()
                    baseUrl = "http://127.0.0.1:1"
                },
            )
        val deadline = System.nanoTime() + 10_000_000_000
        while (!client.state.value.hasConfig && System.nanoTime() < deadline) Thread.sleep(5)
        assertEquals("Get it now", client.getString("checkout.label", "", mapOf("userId" to TestBundle.USER_IN_TREATMENT)))
        client.close()
    }

    @Test
    fun `closing an activity on top of one that is still visible is not a visit to the background`() {
        val main = start()
        // Only now: many apps create their clients when they first need them.
        ActivityLifecycleProvider(application).setListener(listener)
        main.pause()
        val sheet = start()
        sheet.pause()
        main.resume()
        sheet.stop()
        passTime(5_000)
        assertEquals(listOf("foreground"), changes)
    }
}
