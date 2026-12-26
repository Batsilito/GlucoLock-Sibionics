package com.sibionics.lockwidget.widget

import android.app.KeyguardManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.RemoteViews
import com.sibionics.lockwidget.R
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.service.GlucoseChartRenderer
import com.sibionics.lockwidget.ui.LockScreenGadgetActivity
import com.sibionics.lockwidget.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SibionicsGlucoseWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (widgetId in appWidgetIds) {
            val options = appWidgetManager.getAppWidgetOptions(widgetId)
            updateSingleWidget(context, appWidgetManager, widgetId, options)
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        updateSingleWidget(context, appWidgetManager, appWidgetId, newOptions)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH_WIDGET) {
            updateAllWidgets(context)
        }
    }

    companion object {
        const val ACTION_REFRESH_WIDGET = "com.sibionics.lockwidget.ACTION_REFRESH_WIDGET"

        fun updateAllWidgets(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, SibionicsGlucoseWidgetProvider::class.java)
            val ids = mgr.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            for (id in ids) {
                val options = mgr.getAppWidgetOptions(id)
                updateSingleWidget(context, mgr, id, options)
            }
        }

        private fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            options: Bundle?
        ) {
            val views = RemoteViews(context.packageName, R.layout.widget_glucose_gadget)
            val settings = GlucoseRepository.getSettings(context)
            val reading = GlucoseRepository.getLatestReading(context)
            val history = GlucoseRepository.getHistory(context, maxAgeMs = 3 * 60 * 60_000L)

            val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130) ?: 130
            val showSparkline = minHeightDp >= 120
            views.setViewVisibility(
                R.id.widget_sparkline,
                if (showSparkline) View.VISIBLE else View.GONE
            )

            // If device is currently locked, tapping opens the lock-screen safe AMOLED gadget; otherwise dashboard
            val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            val targetActivity = if (km?.isKeyguardLocked == true) {
                LockScreenGadgetActivity::class.java
            } else {
                MainActivity::class.java
            }
            val openIntent = Intent(context, targetActivity)
            val openPi = PendingIntent.getActivity(
                context,
                appWidgetId,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openPi)

            if (reading == null) {
                val neutral = Color.parseColor("#64748B")
                views.setTextViewText(R.id.widget_glucose_value, "--")
                views.setTextViewText(R.id.widget_trend_arrow, "•")
                views.setTextColor(R.id.widget_trend_arrow, neutral)
                views.setTextViewText(R.id.widget_delta_text, "--")
                views.setTextViewText(R.id.widget_unit_text, settings.unit.label)
                views.setTextViewText(R.id.widget_range_badge, "SETUP")
                views.setTextColor(R.id.widget_range_badge, Color.parseColor("#38BDF8"))
                views.setInt(R.id.widget_status_dot, "setBackgroundColor", neutral)
                views.setTextViewText(R.id.widget_updated_text, "Tap to connect SIBIONICS")
            } else {
                val stale = reading.isStale()
                val status = reading.evaluateStatus(settings)
                val accent = if (stale) Color.parseColor("#64748B") else status.colorArgb
                val formattedVal = settings.unit.formatValue(reading.mgdl)
                val formattedDelta = settings.unit.formatDelta(reading.deltaMgdl)
                val clockTime = SimpleDateFormat("HH:mm", Locale.getDefault())
                    .format(Date(reading.timestampMs))

                views.setTextViewText(R.id.widget_glucose_value, formattedVal)
                views.setTextColor(
                    R.id.widget_glucose_value,
                    if (stale) Color.parseColor("#94A3B8") else Color.parseColor("#F8FAFC")
                )
                views.setTextViewText(R.id.widget_trend_arrow, reading.trend.arrow)
                views.setTextColor(R.id.widget_trend_arrow, accent)
                views.setTextViewText(R.id.widget_delta_text, formattedDelta)
                views.setTextViewText(R.id.widget_unit_text, settings.unit.label)
                views.setTextViewText(
                    R.id.widget_range_badge,
                    if (stale) "STALE" else status.badgeText
                )
                views.setTextColor(R.id.widget_range_badge, accent)
                views.setInt(R.id.widget_status_dot, "setBackgroundColor", accent)
                views.setTextViewText(
                    R.id.widget_updated_text,
                    "${reading.trend.description} • ${reading.ageLabel()} ($clockTime)"
                )
            }

            if (showSparkline) {
                val bmp = GlucoseChartRenderer.renderSparklineBitmap(
                    readings = history,
                    settings = settings,
                    widthPx = 440,
                    heightPx = 120
                )
                views.setImageViewBitmap(R.id.widget_sparkline, bmp)
            }

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }
}
