package com.sibionics.lockwidget.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.parser.SibionicsNotificationParser

class SibionicsNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        GlucoseRepository.appendDebugLog(applicationContext, "Notification reader connected")
        scanActiveNotifications(verboseDiagnostic = false)
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        inspectStatusBarNotification(sbn, verboseDiagnostic = false)
    }

    fun scanActiveNotifications(verboseDiagnostic: Boolean) {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        var foundTarget = 0
        for (sbn in active) {
            if (inspectStatusBarNotification(sbn, verboseDiagnostic)) {
                foundTarget++
            }
        }
        if (verboseDiagnostic && foundTarget == 0) {
            val nonSystemPkgs = active
                .mapNotNull { it.packageName }
                .filter { it != applicationContext.packageName && !it.startsWith("com.android.") && it != "android" }
                .distinct()
            GlucoseRepository.appendDebugLog(
                applicationContext,
                "Shade scan: 0 SIBIONICS notifications active (other apps in shade: ${nonSystemPkgs.joinToString(", ").ifEmpty { "none" }})"
            )
        }
    }

    private fun inspectStatusBarNotification(
        sbn: StatusBarNotification,
        verboseDiagnostic: Boolean
    ): Boolean {
        val pkg = sbn.packageName ?: return false
        if (pkg == applicationContext.packageName) return false

        val settings = GlucoseRepository.getSettings(applicationContext)
        if (!SibionicsNotificationParser.isTargetPackage(pkg, settings)) return false

        val notification = sbn.notification ?: return true
        val segments = extractAllNotificationText(notification)
        if (segments.isEmpty()) {
            if (verboseDiagnostic) {
                GlucoseRepository.appendDebugLog(
                    applicationContext,
                    "Note from $pkg has empty text (no glucose number in notification)"
                )
            }
            return true
        }

        val parsed = SibionicsNotificationParser.parseSegments(segments, pkg)
        if (parsed == null) {
            GlucoseRepository.appendDebugLog(
                applicationContext,
                "Note from $pkg (no BG number): ${segments.joinToString(" / ").take(95)}"
            )
            return true
        }

        val now = System.currentTimeMillis()
        val history = GlucoseRepository.getHistory(applicationContext)
        val enriched = SibionicsNotificationParser.buildReadingWithHistory(
            parsed = parsed,
            timestampMs = now,
            sourcePackage = pkg,
            history = history
        )
        GlucoseRepository.recordReading(applicationContext, enriched)
        return true
    }

    private fun extractAllNotificationText(notification: Notification): List<String> {
        val results = LinkedHashSet<String>()

        notification.extras?.let { extras ->
            val keys = listOf(
                Notification.EXTRA_TITLE,
                Notification.EXTRA_TITLE_BIG,
                Notification.EXTRA_TEXT,
                Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_SUB_TEXT,
                Notification.EXTRA_SUMMARY_TEXT,
                Notification.EXTRA_INFO_TEXT
            )
            for (key in keys) {
                val cs = extras.getCharSequence(key)
                if (!cs.isNullOrBlank()) {
                    results.add(cs.toString().trim())
                }
            }
        }

        if (!notification.tickerText.isNullOrBlank()) {
            results.add(notification.tickerText.toString().trim())
        }

        @Suppress("DEPRECATION")
        val remoteViewsList = listOfNotNull(
            notification.bigContentView,
            notification.contentView,
            notification.headsUpContentView
        )
        for (rv in remoteViewsList) {
            results.addAll(RemoteViewsExtractor.extractAllStrings(applicationContext, rv))
        }

        return results.toList()
    }

    companion object {
        @Volatile
        var instance: SibionicsNotificationListenerService? = null
            private set

        fun isNotificationAccessGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ) ?: return false
            val myPkg = context.packageName
            return flat.split(":").any { entry ->
                val cn = ComponentName.unflattenFromString(entry)
                cn?.packageName == myPkg
            }
        }
    }
}
