package io.traffical.android.internal.platform

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import io.traffical.android.DeviceInfoProvider
import java.util.Locale
import java.util.TimeZone

/**
 * The device attributes that every Traffical SDK provides, and the names without `$` that the iOS
 * SDK also has, so that one condition can target both platforms.
 */
internal class DefaultDeviceInfoProvider(
    private val context: Context,
) : DeviceInfoProvider {
    override fun deviceInfo(): Map<String, Any?> {
        val configuration = context.resources.configuration
        val metrics = context.resources.displayMetrics
        val osVersion = Build.VERSION.RELEASE
        val model = Build.MODEL
        val locale = Locale.getDefault().toLanguageTag()
        val timezone = TimeZone.getDefault().id
        val info = LinkedHashMap<String, Any?>()
        info["\$os"] = "android"
        info["\$os_version"] = osVersion
        info["\$device_type"] = deviceType(configuration)
        info["\$device_model"] = model
        info["\$locale"] = locale
        info["\$timezone"] = timezone
        info["osName"] = "android"
        info["osVersion"] = osVersion
        info["deviceModel"] = model
        info["locale"] = locale
        info["timezone"] = timezone
        info["screenWidth"] = (metrics.widthPixels / metrics.density).toInt()
        info["screenHeight"] = (metrics.heightPixels / metrics.density).toInt()
        addAppVersion(info)
        return info
    }

    private fun addAppVersion(info: MutableMap<String, Any?>) {
        val packageInfo =
            try {
                context.packageManager.getPackageInfo(context.packageName, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return
            }
        packageInfo.versionName?.let {
            info["\$app_version"] = it
            info["appVersion"] = it
        }
        // A number, so that conditions can compare it. Version names cannot be compared.
        info["appBuildNumber"] =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode
            }
    }

    /** One of the three values the attribute can have. */
    private fun deviceType(configuration: Configuration): String {
        val uiMode = (context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
        return when {
            uiMode == Configuration.UI_MODE_TYPE_TELEVISION || uiMode == Configuration.UI_MODE_TYPE_DESK -> "desktop"
            configuration.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP -> "tablet"
            else -> "mobile"
        }
    }

    private companion object {
        /** Where Android itself draws the line between phone and tablet layouts. */
        const val TABLET_MIN_WIDTH_DP = 600
    }
}
