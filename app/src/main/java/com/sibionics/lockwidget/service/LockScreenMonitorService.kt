package com.sibionics.lockwidget.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.sibionics.lockwidget.R
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.ui.LockScreenGadgetActivity

class LockScreenMonitorService : Service() {

    private val screenWakeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                SibionicsAccessibilityService.instance?.inspectVisibleWindows(force = true)
                SibionicsNotificationListenerService.instance?.scanActiveNotifications(verboseDiagnostic = false)
                GlucoseRepository.dispatchOutputs(this@LockScreenMonitorService, evaluateAlerts = false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        runCatching {
            registerReceiver(
                screenWakeReceiver,
                android.content.IntentFilter(Intent.ACTION_SCREEN_ON)
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning = true
        ensureChannel(this)
        SibionicsWidgetHostBridge.startListeningAndAttach(this)
        val notification = buildLockScreenNotification(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        runCatching { unregisterReceiver(screenWakeReceiver) }
        SibionicsWidgetHostBridge.stopListening()
        super.onDestroy()
    }

    companion object {
        private const val OLD_CHANNEL_ID = "sibionics_lockscreen_live_card_v1"
        const val CHANNEL_ID = "sibionics_lockscreen_live_card_v2"
        private const val NOTIFICATION_ID = 4201

        @Volatile
        var isRunning: Boolean = false
            private set

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // Remove legacy IMPORTANCE_LOW channel that Android hides on the Lock Screen by default
            runCatching { nm.deleteNotificationChannel(OLD_CHANNEL_ID) }

            // IMPORTANCE_DEFAULT with null sound & no vibration stays 100% quiet while
            // NOT being classified as a "Silent" notification (which Android hides on the Lock Screen).
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Lock-Screen Glucose Card",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Displays your live SIBIONICS blood glucose number on the Lock Screen and status bar"
                setShowBadge(false)
                enableVibration(false)
                enableLights(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(channel)
        }

        fun startOrUpdate(context: Context) {
            ensureChannel(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (isRunning) {
                runCatching {
                    nm.notify(NOTIFICATION_ID, buildLockScreenNotification(context))
                }
                return
            }
            val intent = Intent(context, LockScreenMonitorService::class.java)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                // Fallback if OS restricts background FGS launch: update ongoing public notification directly
                runCatching {
                    nm.notify(NOTIFICATION_ID, buildLockScreenNotification(context))
                }
            }
        }

        fun stop(context: Context) {
            isRunning = false
            runCatching {
                context.stopService(Intent(context, LockScreenMonitorService::class.java))
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIFICATION_ID)
        }

        fun buildLockScreenNotification(context: Context): Notification {
            val settings = GlucoseRepository.getSettings(context)
            val reading = GlucoseRepository.getLatestReading(context)

            // Tapping the Lock-Screen card opens the full-screen AMOLED Lock-Screen Gadget directly over the lock screen!
            val tapIntent = Intent(context, LockScreenGadgetActivity::class.java)
            val tapPi = PendingIntent.getActivity(
                context,
                101,
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val collapsedViews = RemoteViews(context.packageName, R.layout.notification_lockscreen_card)
            val bigViews = RemoteViews(context.packageName, R.layout.notification_lockscreen_card_big)

            val titleText: String
            val bodyText: String
            val accentColor: Int

            if (reading == null) {
                accentColor = Color.parseColor("#64748B")
                titleText = "-- ${settings.unit.label}"
                bodyText = "Waiting for SIBIONICS reading • Tap for Lock-Screen Gadget"

                for (rv in listOf(collapsedViews, bigViews)) {
                    rv.setTextViewText(R.id.notif_glucose_value, "--")
                    rv.setTextViewText(R.id.notif_trend_arrow, "•")
                    rv.setTextColor(R.id.notif_trend_arrow, accentColor)
                    rv.setTextViewText(R.id.notif_unit_delta, settings.unit.label)
                    rv.setTextViewText(R.id.notif_range_badge, "READY")
                    rv.setInt(R.id.notif_status_strip, "setBackgroundColor", accentColor)
                }
                bigViews.setTextViewText(R.id.notif_subtitle, "Waiting for live SIBIONICS data...")
            } else {
                val stale = reading.isStale()
                val status = reading.evaluateStatus(settings)
                accentColor = if (stale) Color.parseColor("#64748B") else status.colorArgb
                val valStr = settings.unit.formatValue(reading.mgdl)
                val deltaStr = settings.unit.formatDelta(reading.deltaMgdl)
                val unitDelta = if (reading.deltaMgdl != null) {
                    "${settings.unit.label} ($deltaStr)"
                } else {
                    settings.unit.label
                }
                val age = reading.ageLabel()
                val badge = if (stale) "STALE" else status.badgeText

                titleText = "$valStr ${reading.trend.arrow}  ${settings.unit.label} ($deltaStr)"
                bodyText = "$badge • ${reading.trend.description} • $age"

                for (rv in listOf(collapsedViews, bigViews)) {
                    rv.setTextViewText(R.id.notif_glucose_value, valStr)
                    rv.setTextViewText(R.id.notif_trend_arrow, reading.trend.arrow)
                    rv.setTextColor(R.id.notif_trend_arrow, accentColor)
                    rv.setTextViewText(R.id.notif_unit_delta, unitDelta)
                    rv.setTextViewText(R.id.notif_range_badge, badge)
                    rv.setTextColor(R.id.notif_range_badge, accentColor)
                    rv.setInt(R.id.notif_status_strip, "setBackgroundColor", accentColor)
                }
                bigViews.setTextViewText(
                    R.id.notif_subtitle,
                    "${reading.trend.description} • $age • Tap for Big Display"
                )
            }

            val smallIcon = GlucoseChartRenderer.createStatusBarNumberIcon(reading?.mgdl, settings.unit)

            // Explicit publicVersion ensures the live glucose number is still visible even when
            // the phone's global Lock Screen setting is "Hide sensitive content".
            val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(smallIcon)
                .setContentTitle(titleText)
                .setContentText(bodyText)
                .setColor(accentColor)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build()

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(smallIcon)
                .setContentTitle(titleText)
                .setContentText(bodyText)
                .setCustomContentView(collapsedViews)
                .setCustomBigContentView(bigViews)
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setPublicVersion(publicVersion)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setColor(accentColor)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(tapPi)
                .build()
        }
    }
}
