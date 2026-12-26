package com.sibionics.lockwidget.data

import android.content.Context
import android.content.Intent
import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.GlucoseTrend
import com.sibionics.lockwidget.model.GlucoseUnit
import com.sibionics.lockwidget.model.UserSettings
import com.sibionics.lockwidget.service.AlertManager
import com.sibionics.lockwidget.service.LockScreenMonitorService
import com.sibionics.lockwidget.widget.SibionicsGlucoseWidgetProvider
import org.json.JSONArray
import org.json.JSONObject

object GlucoseRepository {

    const val ACTION_GLUCOSE_UPDATED = "com.sibionics.lockwidget.ACTION_GLUCOSE_UPDATED"
    private const val PREFS_NAME = "sibionics_lock_widget_prefs"

    private const val KEY_LATEST_READING = "latest_reading_json"
    private const val KEY_HISTORY_JSON = "history_readings_json"
    private const val KEY_DEBUG_LOG = "debug_inspector_log"

    private const val KEY_UNIT = "unit"
    private const val KEY_URGENT_LOW = "urgent_low_mgdl"
    private const val KEY_LOW = "low_mgdl"
    private const val KEY_HIGH = "high_mgdl"
    private const val KEY_URGENT_HIGH = "urgent_high_mgdl"
    private const val KEY_LOCK_CARD_ENABLED = "lock_card_enabled"
    private const val KEY_ALERTS_ENABLED = "alerts_enabled"
    private const val KEY_MATCH_ALL_SISENSING = "match_all_sisensing"
    private const val KEY_CUSTOM_PKG = "custom_package_name"
    private const val KEY_SNOOZE_UNTIL = "snooze_until_ms"
    private const val KEY_BOUND_WIDGET_ID = "bound_sibionics_widget_id"
    private const val KEY_BOUND_WIDGET_PROVIDER = "bound_sibionics_widget_provider"

    private const val MAX_HISTORY_POINTS = 288 // 24 hours at 5-min intervals
    private const val TWENTY_FOUR_HOURS_MS = 24 * 60 * 60_000L

    fun getSettings(context: Context): UserSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val unitName = prefs.getString(KEY_UNIT, GlucoseUnit.MG_DL.name) ?: GlucoseUnit.MG_DL.name
        val unit = runCatching { GlucoseUnit.valueOf(unitName) }.getOrDefault(GlucoseUnit.MG_DL)
        return UserSettings(
            unit = unit,
            urgentLowMgdl = prefs.getInt(KEY_URGENT_LOW, 54),
            lowThresholdMgdl = prefs.getInt(KEY_LOW, 70),
            highThresholdMgdl = prefs.getInt(KEY_HIGH, 180),
            urgentHighMgdl = prefs.getInt(KEY_URGENT_HIGH, 250),
            lockScreenCardEnabled = prefs.getBoolean(KEY_LOCK_CARD_ENABLED, true),
            alertsEnabled = prefs.getBoolean(KEY_ALERTS_ENABLED, true),
            matchAllSisensing = prefs.getBoolean(KEY_MATCH_ALL_SISENSING, true),
            customPackageName = prefs.getString(KEY_CUSTOM_PKG, "") ?: "",
            snoozeUntilMs = prefs.getLong(KEY_SNOOZE_UNTIL, 0L),
            boundWidgetId = prefs.getInt(KEY_BOUND_WIDGET_ID, -1),
            boundWidgetProvider = prefs.getString(KEY_BOUND_WIDGET_PROVIDER, "") ?: ""
        )
    }

    fun saveSettings(context: Context, settings: UserSettings) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_UNIT, settings.unit.name)
            .putInt(KEY_URGENT_LOW, settings.urgentLowMgdl.coerceIn(40, 80))
            .putInt(KEY_LOW, settings.lowThresholdMgdl.coerceIn(55, 110))
            .putInt(KEY_HIGH, settings.highThresholdMgdl.coerceIn(120, 300))
            .putInt(KEY_URGENT_HIGH, settings.urgentHighMgdl.coerceIn(180, 380))
            .putBoolean(KEY_LOCK_CARD_ENABLED, settings.lockScreenCardEnabled)
            .putBoolean(KEY_ALERTS_ENABLED, settings.alertsEnabled)
            .putBoolean(KEY_MATCH_ALL_SISENSING, settings.matchAllSisensing)
            .putString(KEY_CUSTOM_PKG, settings.customPackageName.trim())
            .putLong(KEY_SNOOZE_UNTIL, settings.snoozeUntilMs)
            .putInt(KEY_BOUND_WIDGET_ID, settings.boundWidgetId)
            .putString(KEY_BOUND_WIDGET_PROVIDER, settings.boundWidgetProvider)
            .apply()

        dispatchOutputs(context, evaluateAlerts = false)
    }

    fun snoozeAlerts(context: Context, durationMinutes: Int = 30) {
        val until = System.currentTimeMillis() + durationMinutes * 60_000L
        val current = getSettings(context)
        saveSettings(context, current.copy(snoozeUntilMs = until))
        appendDebugLog(context, "Alerts snoozed for $durationMinutes min")
    }

    fun getLatestReading(context: Context): GlucoseReading? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LATEST_READING, null) ?: return null
        return runCatching { readingFromJson(JSONObject(raw)) }.getOrNull()
    }

    fun getHistory(context: Context, maxAgeMs: Long = TWENTY_FOUR_HOURS_MS): List<GlucoseReading> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY_JSON, null) ?: return emptyList()
        val cutoff = System.currentTimeMillis() - maxAgeMs
        return runCatching {
            val arr = JSONArray(raw)
            val list = ArrayList<GlucoseReading>(arr.length())
            for (i in 0 until arr.length()) {
                val item = readingFromJson(arr.getJSONObject(i))
                if (item.timestampMs >= cutoff) {
                    list.add(item)
                }
            }
            list.sortedBy { it.timestampMs }
        }.getOrDefault(emptyList())
    }

    /**
     * Records a new live reading, deduplicating rapid identical notification reposts,
     * and immediately updates Home/Lock widgets, persistent Lock-Screen card, UI, and alerts.
     */
    fun recordReading(context: Context, reading: GlucoseReading, forceAccept: Boolean = false): Boolean {
        val previous = getLatestReading(context)
        if (!forceAccept && previous != null) {
            val elapsed = reading.timestampMs - previous.timestampMs
            if (previous.mgdl == reading.mgdl && previous.trend == reading.trend && elapsed in 0..45_000L) {
                return false
            }
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val history = getHistory(context).toMutableList()
        history.add(reading)
        val trimmed = history
            .sortedBy { it.timestampMs }
            .takeLast(MAX_HISTORY_POINTS)

        val arr = JSONArray()
        for (item in trimmed) {
            arr.put(readingToJson(item))
        }

        prefs.edit()
            .putString(KEY_LATEST_READING, readingToJson(reading).toString())
            .putString(KEY_HISTORY_JSON, arr.toString())
            .apply()

        appendDebugLog(
            context,
            "Live reading: ${reading.mgdl} mg/dL (${reading.trend.arrow}) from ${reading.sourcePackage}"
        )

        dispatchOutputs(context, evaluateAlerts = true)
        return true
    }

    fun dispatchOutputs(context: Context, evaluateAlerts: Boolean) {
        val appCtx = context.applicationContext
        val settings = getSettings(appCtx)
        val latest = getLatestReading(appCtx)

        // 1. Refresh all Home & Lock Screen AppWidgets
        SibionicsGlucoseWidgetProvider.updateAllWidgets(appCtx)

        // 2. Refresh or stop Persistent Lock-Screen Foreground Card
        if (settings.lockScreenCardEnabled) {
            LockScreenMonitorService.startOrUpdate(appCtx)
        } else {
            LockScreenMonitorService.stop(appCtx)
        }

        // 3. Evaluate High / Low Glucose Alerts
        if (evaluateAlerts && latest != null && settings.alertsEnabled) {
            AlertManager.evaluateAndAlert(appCtx, latest, settings)
        }

        // 4. Notify open UI screens
        val intent = Intent(ACTION_GLUCOSE_UPDATED).setPackage(appCtx.packageName)
        appCtx.sendBroadcast(intent)
    }

    fun appendDebugLog(context: Context, line: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        val existing = prefs.getString(KEY_DEBUG_LOG, "") ?: ""
        val updated = (listOf("[$time] $line") + existing.lines().filter { it.isNotBlank() })
            .take(18)
            .joinToString("\n")
        prefs.edit().putString(KEY_DEBUG_LOG, updated).apply()
    }

    fun getDebugLog(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DEBUG_LOG, "Waiting for SIBIONICS notification...") ?: ""
    }

    private fun readingToJson(r: GlucoseReading): JSONObject {
        return JSONObject().apply {
            put("mgdl", r.mgdl)
            put("timestampMs", r.timestampMs)
            put("trend", r.trend.name)
            if (r.deltaMgdl != null) put("deltaMgdl", r.deltaMgdl)
            if (r.ratePerMin != null) put("ratePerMin", r.ratePerMin)
            put("sourcePackage", r.sourcePackage)
            put("rawText", r.rawText)
        }
    }

    private fun readingFromJson(obj: JSONObject): GlucoseReading {
        val trendName = obj.optString("trend", GlucoseTrend.FLAT.name)
        val trend = runCatching { GlucoseTrend.valueOf(trendName) }.getOrDefault(GlucoseTrend.FLAT)
        return GlucoseReading(
            mgdl = obj.getInt("mgdl"),
            timestampMs = obj.getLong("timestampMs"),
            trend = trend,
            deltaMgdl = if (obj.has("deltaMgdl")) obj.getInt("deltaMgdl") else null,
            ratePerMin = if (obj.has("ratePerMin")) obj.getDouble("ratePerMin") else null,
            sourcePackage = obj.optString("sourcePackage", "com.sisensing.sijoy"),
            rawText = obj.optString("rawText", "")
        )
    }
}
