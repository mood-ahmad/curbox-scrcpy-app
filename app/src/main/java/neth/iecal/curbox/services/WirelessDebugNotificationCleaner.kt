package neth.iecal.curbox.services

import android.app.Notification
import android.content.res.Resources
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import neth.iecal.curbox.utils.privileged.adb.NavLog

/**
 * Removes the Android system "Wireless debugging connected" notification.
 *
 * Horus keeps Wireless debugging alive for Direct ADB, and Android posts that notification each
 * time the link comes back. This service only looks at notifications posted by the Android system
 * itself and only acts when the title is exactly the system's own "Wireless debugging connected"
 * string for the phone's current language (or the English text). It never reads or stores the
 * content of any other notification.
 *
 * Android does not let a listener remove ongoing notifications on every version, so a failed
 * cancel is logged to the Event Log (DIRECT_ADB_NAV) with the flags, and a snooze is tried as a
 * second step.
 */
class WirelessDebugNotificationCleaner : NotificationListenerService() {

    override fun onListenerConnected() {
        NavLog.log(applicationContext, "wd-cleaner: listener connected")
        try {
            activeNotifications?.forEach { handle(it, "connected-scan") }
        } catch (t: Throwable) {
            NavLog.log(applicationContext, "wd-cleaner: scan failed " + t.javaClass.simpleName)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        handle(sbn, "posted")
    }

    private fun handle(sbn: StatusBarNotification, source: String) {
        try {
            if (!isSystemPackage(sbn.packageName)) return
            val extras = sbn.notification?.extras ?: return
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            if (!matchesWirelessDebuggingTitle(title)) return

            val flags = sbn.notification.flags
            NavLog.log(
                applicationContext,
                "wd-cleaner: match pkg=" + sbn.packageName + " id=" + sbn.id +
                    " channel=" + sbn.notification.channelId + " flags=" + flags + " via=" + source
            )
            try {
                cancelNotification(sbn.key)
                NavLog.log(applicationContext, "wd-cleaner: cancel requested")
            } catch (t: Throwable) {
                NavLog.log(applicationContext, "wd-cleaner: cancel failed " + t.javaClass.simpleName)
            }
            val ongoing = flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_NO_CLEAR) != 0
            if (ongoing) {
                try {
                    snoozeNotification(sbn.key, SNOOZE_MS)
                    NavLog.log(applicationContext, "wd-cleaner: snooze requested (ongoing)")
                } catch (t: Throwable) {
                    NavLog.log(applicationContext, "wd-cleaner: snooze failed " + t.javaClass.simpleName)
                }
            }
        } catch (t: Throwable) {
            NavLog.log(applicationContext, "wd-cleaner: error " + t.javaClass.simpleName)
        }
    }

    private fun isSystemPackage(pkg: String?): Boolean =
        pkg == "android" || pkg == "com.android.settings" || pkg == "com.android.shell" ||
            pkg == "com.android.systemui"

    private fun matchesWirelessDebuggingTitle(title: String): Boolean {
        if (title.isEmpty()) return false
        if (title.equals("Wireless debugging connected", ignoreCase = true)) return true
        return try {
            val res = Resources.getSystem()
            val id = res.getIdentifier("adbwifi_active_title", "string", "android")
            id != 0 && title.equals(res.getString(id).trim(), ignoreCase = true)
        } catch (_: Throwable) {
            false
        }
    }

    private companion object {
        const val SNOOZE_MS = 60L * 60L * 1000L
    }
}
