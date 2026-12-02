package neth.iecal.curbox.utils.privileged.adb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.utils.PermissionUtils

/**
 * Decides which guidance cards Direct Access should show.
 *
 * Everything here is decided from the Android version and from runtime
 * probes (settings values, network capabilities, permission state). Nothing
 * depends on the device model, the system language or on text found in the
 * Settings app, so the same logic holds on every device.
 */
object DirectAccessGuidance {

    enum class Card {
        /** Android 10 or older: Wireless debugging does not exist. */
        ANDROID_10_OR_OLDER,
        DEVELOPER_OPTIONS_OFF,
        WIFI_NEEDED,
        ACCESSIBILITY_OFF,
        NOTIFICATIONS_BLOCKED,
        MANUAL_PAIRING,
        PAIRED_NOT_CONNECTED
    }

    /** Capability group that picks the automatic path. Logged for diagnostics. */
    enum class Group {
        LEGACY_NO_WIRELESS_DEBUGGING,
        ANDROID_11_12,
        ANDROID_13_14,
        ANDROID_15_PLUS
    }

    fun group(sdk: Int = Build.VERSION.SDK_INT): Group = when {
        sdk < 30 -> Group.LEGACY_NO_WIRELESS_DEBUGGING
        sdk < 33 -> Group.ANDROID_11_12
        sdk < 35 -> Group.ANDROID_13_14
        else -> Group.ANDROID_15_PLUS
    }

    /**
     * Cards for conditions that can be detected right now, most important
     * first. [extra] adds cards that only the pairing flow knows about, for
     * example a failed connect after a successful pairing.
     */
    fun evaluate(
        context: Context,
        extra: Set<Card> = emptySet(),
        deepChecks: Boolean = false
    ): List<Card> {
        val app = context.applicationContext
        val cards = linkedSetOf<Card>()

        if (group() == Group.LEGACY_NO_WIRELESS_DEBUGGING) {
            cards.add(Card.ANDROID_10_OR_OLDER)
            return cards.toList()
        }

        // Wi-Fi is the one condition that is both reliable and a hard
        // blocker, so it is always checked. The rest are checked only when
        // something already failed or the user asked for help, so a working
        // setup never sees a card.
        if (!onWifi(app)) cards.add(Card.WIFI_NEEDED)
        if (deepChecks || extra.isNotEmpty()) {
            if (!developerOptionsEnabled(app)) cards.add(Card.DEVELOPER_OPTIONS_OFF)
            if (!accessibilityEnabled(app)) cards.add(Card.ACCESSIBILITY_OFF)
            if (notificationsBlocked(app)) cards.add(Card.NOTIFICATIONS_BLOCKED)
        }
        cards.addAll(extra)
        return cards.toList()
    }

    private fun developerOptionsEnabled(context: Context): Boolean = try {
        Settings.Global.getInt(
            context.contentResolver,
            Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
            0
        ) != 0
    } catch (_: Throwable) {
        true
    }

    private fun onWifi(context: Context): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val network = cm?.activeNetwork
        val caps = if (network != null) cm.getNetworkCapabilities(network) else null
        caps != null &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    } catch (_: Throwable) {
        true
    }

    /**
     * True when the service is on by any of three views of the same fact, so
     * a vendor that writes the component name differently is not mistaken
     * for "off".
     */
    private fun accessibilityEnabled(context: Context): Boolean = try {
        val strict = PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)
        if (strict) {
            true
        } else {
            val raw = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val byName = raw.split(':').any {
                it.startsWith(context.packageName + "/", ignoreCase = true) &&
                    it.endsWith("AppBlockerService", ignoreCase = true)
            }
            val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
                as? android.view.accessibility.AccessibilityManager
            val byManager = am?.getEnabledAccessibilityServiceList(
                android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
            )?.any {
                it.resolveInfo?.serviceInfo?.packageName == context.packageName &&
                    it.resolveInfo?.serviceInfo?.name?.endsWith("AppBlockerService") == true
            } == true
            byName || byManager
        }
    } catch (_: Throwable) {
        true
    }

    private fun notificationsBlocked(context: Context): Boolean = try {
        !androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
    } catch (_: Throwable) {
        false
    }
}
