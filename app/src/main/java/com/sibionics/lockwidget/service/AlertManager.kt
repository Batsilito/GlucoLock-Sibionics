package com.sibionics.lockwidget.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.model.GlucoseRangeStatus
import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.UserSettings
import com.sibionics.lockwidget.ui.LockScreenGadgetActivity

object AlertManager {

    const val ALERT_CHANNEL_ID = "sibionics_glucose_alerts_v1"
    const val ACTION_SNOOZE_ALERTS = "com.sibionics.lockwidget.ACTION_SNOOZE_ALERTS"
    private const val ALERT_NOTIFICATION_ID = 4202
    private const val MIN_ALERT_REPEAT_MS = 15 * 60_000L

    private var lastAlertTimeMs: Long = 0L
    private var lastAlertStatus: GlucoseRangeStatus = GlucoseRangeStatus.IN_RANGE

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            ALERT_CHANNEL_ID,
            "High & Low Glucose Alerts",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Urgent lock-screen alerts when blood glucose is out of target range"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 600)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    fun evaluateAndAlert(context: Context, reading: GlucoseReading, settings: UserSettings) {
        ensureChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val status = reading.evaluateStatus(settings)

        if (status == GlucoseRangeStatus.IN_RANGE) {
            lastAlertStatus = GlucoseRangeStatus.IN_RANGE
            nm.cancel(ALERT_NOTIFICATION_ID)
            return
        }

        val now = System.currentTimeMillis()
        if (now < settings.snoozeUntilMs && status != GlucoseRangeStatus.URGENT_LOW) {
            // Snoozed (Urgent Low < 54 mg/dL always breaks through snooze for safety)
            return
        }

        val isEscalation = status != lastAlertStatus &&
            (status == GlucoseRangeStatus.URGENT_LOW || status == GlucoseRangeStatus.URGENT_HIGH)
        if (!isEscalation && (now - lastAlertTimeMs) < MIN_ALERT_REPEAT_MS && status == lastAlertStatus) {
            return
        }

        lastAlertTimeMs = now
        lastAlertStatus = status

        val formattedValue = settings.unit.formatValue(reading.mgdl)
        val title = "${status.badgeText}: $formattedValue ${settings.unit.label} ${reading.trend.arrow}"
        val body = when (status) {
            GlucoseRangeStatus.URGENT_LOW -> "Urgent low glucose detected (${reading.trend.description}). Check blood glucose immediately."
            GlucoseRangeStatus.LOW -> "Glucose is below ${settings.unit.formatValue(settings.lowThresholdMgdl)} ${settings.unit.label} (${reading.trend.description})."
            GlucoseRangeStatus.HIGH -> "Glucose is above ${settings.unit.formatValue(settings.highThresholdMgdl)} ${settings.unit.label} (${reading.trend.description})."
            GlucoseRangeStatus.URGENT_HIGH -> "Urgent high glucose detected (${reading.trend.description})."
            GlucoseRangeStatus.IN_RANGE -> ""
        }

        val openGadgetIntent = Intent(context, LockScreenGadgetActivity::class.java)
        val contentPi = PendingIntent.getActivity(
            context,
            201,
            openGadgetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val snoozeIntent = Intent(context, ExternalGlucoseBroadcastReceiver::class.java).apply {
            action = ACTION_SNOOZE_ALERTS
        }
        val snoozePi = PendingIntent.getBroadcast(
            context,
            202,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
            .setSmallIcon(GlucoseChartRenderer.createStatusBarNumberIcon(reading.mgdl, settings.unit))
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setColor(status.colorArgb)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(contentPi)
            .addAction(0, "Snooze 30m", snoozePi)
            .build()

        nm.notify(ALERT_NOTIFICATION_ID, notification)
        triggerAlertVibration(context)
    }

    fun dismissActiveAlert(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(ALERT_NOTIFICATION_ID)
    }

    private fun triggerAlertVibration(context: Context) {
        runCatching {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            vibrator.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 350, 150, 350), -1)
            )
        }
    }
}
