package com.sibionics.lockwidget.service

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.parser.SibionicsNotificationParser

/**
 * Hosts SIBIONICS's own Android AppWidget (if provided by the installed SIBIONICS APK) inside our
 * 24/7 Foreground Service so that every 5-minute background widget push from SIBIONICS is captured
 * live — even while the phone screen is off and locked!
 */
object SibionicsWidgetHostBridge {

    const val HOST_ID = 0x51B1
    private var appWidgetHost: CapturingAppWidgetHost? = null
    private var activeHostView: CapturingAppWidgetHostView? = null
    private var listening = false

    fun getOrCreateHost(context: Context): AppWidgetHost {
        val appCtx = context.applicationContext
        val existing = appWidgetHost
        if (existing != null) return existing
        val created = CapturingAppWidgetHost(appCtx, HOST_ID)
        appWidgetHost = created
        return created
    }

    /**
     * Finds all installed AppWidgetProviders belonging to SIBIONICS (or all third-party widgets as fallback).
     */
    fun findSibionicsWidgetProviders(context: Context): List<AppWidgetProviderInfo> {
        val mgr = AppWidgetManager.getInstance(context)
        val settings = GlucoseRepository.getSettings(context)
        return mgr.installedProviders.filter { info ->
            val pkg = info.provider.packageName
            pkg != context.packageName && (
                SibionicsNotificationParser.isTargetPackage(pkg, settings) ||
                    pkg.contains("sisensing", ignoreCase = true) ||
                    pkg.contains("sibionics", ignoreCase = true) ||
                    pkg.contains("sijoy", ignoreCase = true)
                )
        }
    }

    fun findAllExternalWidgetProviders(context: Context): List<AppWidgetProviderInfo> {
        val mgr = AppWidgetManager.getInstance(context)
        return mgr.installedProviders.filter { it.provider.packageName != context.packageName }
    }

    fun startListeningAndAttach(context: Context) {
        val appCtx = context.applicationContext
        val settings = GlucoseRepository.getSettings(appCtx)
        val widgetId = settings.boundWidgetId
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return

        val host = getOrCreateHost(appCtx) as CapturingAppWidgetHost
        runCatching {
            if (!listening) {
                host.startListening()
                listening = true
            }
            val mgr = AppWidgetManager.getInstance(appCtx)
            val info = mgr.getAppWidgetInfo(widgetId)
            if (info != null) {
                val view = host.createView(appCtx, widgetId, info) as CapturingAppWidgetHostView
                activeHostView = view
                view.inspectCurrentHierarchy("WidgetBridge attach")
            } else {
                GlucoseRepository.appendDebugLog(appCtx, "Bound widget ID $widgetId no longer valid")
            }
        }.onFailure { e ->
            GlucoseRepository.appendDebugLog(appCtx, "WidgetBridge error: ${e.javaClass.simpleName}")
        }
    }

    fun stopListening() {
        runCatching {
            if (listening) {
                appWidgetHost?.stopListening()
                listening = false
            }
        }
    }

    fun clearBoundWidget(context: Context) {
        val appCtx = context.applicationContext
        val settings = GlucoseRepository.getSettings(appCtx)
        if (settings.boundWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            runCatching { getOrCreateHost(appCtx).deleteAppWidgetId(settings.boundWidgetId) }
        }
        activeHostView = null
        GlucoseRepository.saveSettings(
            appCtx,
            settings.copy(
                boundWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID,
                boundWidgetProvider = ""
            )
        )
    }

    private class CapturingAppWidgetHost(
        context: Context,
        hostId: Int
    ) : AppWidgetHost(context, hostId) {
        override fun onCreateView(
            context: Context,
            appWidgetId: Int,
            appWidget: AppWidgetProviderInfo?
        ): AppWidgetHostView {
            return CapturingAppWidgetHostView(context.applicationContext)
        }
    }

    private class CapturingAppWidgetHostView(
        private val appCtx: Context
    ) : AppWidgetHostView(appCtx) {

        override fun updateAppWidget(remoteViews: RemoteViews?) {
            runCatching { super.updateAppWidget(remoteViews) }

            val providerPkg = appWidgetInfo?.provider?.packageName ?: "SIBIONICS Widget"
            val segments = LinkedHashSet<String>()

            // 1. Extract directly from incoming RemoteViews actions & inflation
            segments.addAll(RemoteViewsExtractor.extractAllStrings(appCtx, remoteViews))

            // 2. Also extract from our rendered AppWidgetHostView child views
            RemoteViewsExtractor.collectFromViewHierarchy(this, segments)

            processExtractedWidgetStrings(providerPkg, segments.toList())
        }

        fun inspectCurrentHierarchy(reason: String) {
            val providerPkg = appWidgetInfo?.provider?.packageName ?: "SIBIONICS Widget"
            val segments = LinkedHashSet<String>()
            RemoteViewsExtractor.collectFromViewHierarchy(this, segments)
            if (segments.isNotEmpty()) {
                processExtractedWidgetStrings(providerPkg, segments.toList())
            } else {
                GlucoseRepository.appendDebugLog(appCtx, "$reason: waiting for widget push from $providerPkg")
            }
        }

        private fun processExtractedWidgetStrings(providerPkg: String, segments: List<String>) {
            if (segments.isEmpty()) return
            val parsed = SibionicsNotificationParser.parseSegments(segments, providerPkg)
            if (parsed != null) {
                val now = System.currentTimeMillis()
                val history = GlucoseRepository.getHistory(appCtx)
                val reading = SibionicsNotificationParser.buildReadingWithHistory(
                    parsed = parsed,
                    timestampMs = now,
                    sourcePackage = "$providerPkg (Widget)",
                    history = history
                )
                GlucoseRepository.recordReading(appCtx, reading)
            } else {
                GlucoseRepository.appendDebugLog(
                    appCtx,
                    "Widget text from $providerPkg: ${segments.joinToString(" / ").take(90)}"
                )
            }
        }
    }
}
