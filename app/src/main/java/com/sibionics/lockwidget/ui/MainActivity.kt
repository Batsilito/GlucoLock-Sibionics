package com.sibionics.lockwidget.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sibionics.lockwidget.R
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.GlucoseTrend
import com.sibionics.lockwidget.model.GlucoseUnit
import com.sibionics.lockwidget.parser.SibionicsNotificationParser
import com.sibionics.lockwidget.service.GlucoseChartRenderer
import com.sibionics.lockwidget.service.LockScreenMonitorService
import com.sibionics.lockwidget.service.SibionicsAccessibilityService
import com.sibionics.lockwidget.service.SibionicsNotificationListenerService
import com.sibionics.lockwidget.service.SibionicsWidgetHostBridge
import com.sibionics.lockwidget.widget.SibionicsGlucoseWidgetProvider
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private var pendingBindWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingBindProvider: AppWidgetProviderInfo? = null

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshDashboard()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindControls()
        loadSettingsIntoForm()
        requestPostNotificationsIfNeeded()
        GlucoseRepository.dispatchOutputs(this, evaluateAlerts = false)
    }

    private fun requestPostNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQ_POST_NOTIFICATIONS
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_POST_NOTIFICATIONS) {
            GlucoseRepository.dispatchOutputs(this, evaluateAlerts = false)
            refreshPermissionBadges()
        }
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            updateReceiver,
            IntentFilter(GlucoseRepository.ACTION_GLUCOSE_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refreshDashboard()
    }

    override fun onResume() {
        super.onResume()
        refreshPermissionBadges()
        refreshDashboard()
    }

    override fun onStop() {
        unregisterReceiver(updateReceiver)
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)

        when (requestCode) {
            REQ_BIND_SIBIONICS_WIDGET -> {
                val widgetId = pendingBindWidgetId
                val providerInfo = pendingBindProvider
                if (resultCode == Activity.RESULT_OK &&
                    widgetId != AppWidgetManager.INVALID_APPWIDGET_ID &&
                    providerInfo != null
                ) {
                    if (providerInfo.configure != null) {
                        runCatching {
                            SibionicsWidgetHostBridge.getOrCreateHost(this)
                                .startAppWidgetConfigureActivityForResult(
                                    this,
                                    widgetId,
                                    0,
                                    REQ_CONFIGURE_SIBIONICS_WIDGET,
                                    null
                                )
                        }.onFailure {
                            finalizeWidgetBinding(widgetId, providerInfo)
                        }
                    } else {
                        finalizeWidgetBinding(widgetId, providerInfo)
                    }
                } else {
                    if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        runCatching {
                            SibionicsWidgetHostBridge.getOrCreateHost(this).deleteAppWidgetId(widgetId)
                        }
                    }
                    pendingBindWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
                    pendingBindProvider = null
                }
            }

            REQ_CONFIGURE_SIBIONICS_WIDGET -> {
                val widgetId = pendingBindWidgetId
                val providerInfo = pendingBindProvider
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID && providerInfo != null) {
                    finalizeWidgetBinding(widgetId, providerInfo)
                }
            }
        }
    }

    private fun finalizeWidgetBinding(widgetId: Int, providerInfo: AppWidgetProviderInfo) {
        val current = GlucoseRepository.getSettings(this)
        GlucoseRepository.saveSettings(
            this,
            current.copy(
                boundWidgetId = widgetId,
                boundWidgetProvider = providerInfo.provider.flattenToShortString()
            )
        )
        GlucoseRepository.appendDebugLog(
            this,
            "Bound 24/7 Widget Bridge to ${providerInfo.provider.flattenToShortString()}"
        )
        SibionicsWidgetHostBridge.startListeningAndAttach(this)
        pendingBindWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingBindProvider = null
        refreshPermissionBadges()
        refreshDashboard()
        Toast.makeText(this, "SIBIONICS Widget Bridge connected!", Toast.LENGTH_SHORT).show()
    }

    @SuppressLint("BatteryLife")
    private fun bindControls() {
        findViewById<Button>(R.id.btn_preview_lock_gadget).setOnClickListener {
            startActivity(Intent(this, LockScreenGadgetActivity::class.java))
        }

        // ENGINE A: Bind SIBIONICS's own Android AppWidget into our 24/7 Foreground Host
        findViewById<Button>(R.id.btn_bind_sibionics_widget).setOnClickListener {
            startSibionicsWidgetBridgeFlow()
        }

        // ENGINE B: Enable Accessibility Live Screen & Home-Widget Reader
        findViewById<Button>(R.id.btn_enable_accessibility).setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(
                    this,
                    "Tap 'Installed apps' (or Downloaded apps) -> GlucoLock SIBIONICS Live Screen Reader -> Turn ON",
                    Toast.LENGTH_LONG
                ).show()
            }.onFailure {
                Toast.makeText(this, "Open Settings -> Accessibility", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btn_open_sibionics_app).setOnClickListener {
            launchInstalledSibionicsApp()
        }

        // ENGINE C: Notification Access & App Info
        findViewById<Button>(R.id.btn_enable_listener).setOnClickListener {
            runCatching {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }.onFailure {
                Toast.makeText(this, "Open Settings -> Notification Access", Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btn_open_app_info).setOnClickListener {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        }

        findViewById<Button>(R.id.btn_allow_notifications).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_POST_NOTIFICATIONS
                )
            } else {
                LockScreenMonitorService.ensureChannel(this)
                val channelIntent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, LockScreenMonitorService.CHANNEL_ID)
                }
                runCatching {
                    startActivity(channelIntent)
                    Toast.makeText(
                        this,
                        "Set 'Lock screen' to Show content & keep Notifications ON",
                        Toast.LENGTH_LONG
                    ).show()
                }.onFailure {
                    val appIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    }
                    startActivity(appIntent)
                }
            }
        }

        findViewById<Button>(R.id.btn_battery_unrestricted).setOnClickListener {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                runCatching {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                }.onFailure {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            } else {
                Toast.makeText(this, "Battery is already unrestricted!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btn_pin_widget).setOnClickListener {
            val mgr = AppWidgetManager.getInstance(this)
            val provider = ComponentName(this, SibionicsGlucoseWidgetProvider::class.java)
            if (mgr.isRequestPinAppWidgetSupported) {
                mgr.requestPinAppWidget(provider, null, null)
            } else {
                Toast.makeText(
                    this,
                    "Long-press your Home or Lock Screen -> Widgets -> SIBIONICS Glucose Gadget",
                    Toast.LENGTH_LONG
                ).show()
            }
        }

        findViewById<Button>(R.id.btn_save_settings).setOnClickListener {
            saveFormSettings()
        }

        findViewById<Button>(R.id.btn_scan_sources).setOnClickListener {
            runFullPhoneDiagnosticScan()
        }

        findViewById<Button>(R.id.btn_sim_normal).setOnClickListener {
            simulateReading(114, GlucoseTrend.FLAT)
        }
        findViewById<Button>(R.id.btn_sim_rising).setOnClickListener {
            simulateReading(158, GlucoseTrend.FORTY_FIVE_UP)
        }
        findViewById<Button>(R.id.btn_sim_high).setOnClickListener {
            simulateReading(218, GlucoseTrend.SINGLE_UP)
        }
        findViewById<Button>(R.id.btn_sim_low).setOnClickListener {
            simulateReading(61, GlucoseTrend.FORTY_FIVE_DOWN)
        }
    }

    private fun startSibionicsWidgetBridgeFlow() {
        val sibProviders = SibionicsWidgetHostBridge.findSibionicsWidgetProviders(this)
        if (sibProviders.size == 1) {
            requestBindProvider(sibProviders.first())
            return
        }
        if (sibProviders.size > 1) {
            showProviderChooserDialog("Select SIBIONICS Widget", sibProviders)
            return
        }

        // No sisensing/sibionics widget found automatically — check all external widgets in case of regional package name
        val allProviders = SibionicsWidgetHostBridge.findAllExternalWidgetProviders(this)
        AlertDialog.Builder(this)
            .setTitle("No SIBIONICS Widget Detected")
            .setMessage(
                "Your installed SIBIONICS Android app version does not publish an Android Home-Screen Widget.\n\n" +
                    "• Use Engine B ('Enable Screen Reader') right below to read the glucose number directly from the SIBIONICS app screen!\n" +
                    "• Or if your CGM app is listed under a different name, tap 'Pick Widget Manually'."
            )
            .setPositiveButton("Enable Screen Reader") { _, _ ->
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            .setNeutralButton("Pick Widget Manually") { _, _ ->
                if (allProviders.isEmpty()) {
                    Toast.makeText(this, "No third-party widgets found on device", Toast.LENGTH_SHORT).show()
                } else {
                    showProviderChooserDialog("Select CGM Widget", allProviders)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showProviderChooserDialog(title: String, providers: List<AppWidgetProviderInfo>) {
        val labels = providers.map { info ->
            val label = runCatching { info.loadLabel(packageManager) }.getOrNull() ?: info.provider.shortClassName
            "$label (${info.provider.packageName})"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                requestBindProvider(providers[which])
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun requestBindProvider(providerInfo: AppWidgetProviderInfo) {
        // Clean up old bound widget ID first if re-binding
        SibionicsWidgetHostBridge.clearBoundWidget(this)

        val host = SibionicsWidgetHostBridge.getOrCreateHost(this)
        val widgetId = host.allocateAppWidgetId()
        val mgr = AppWidgetManager.getInstance(this)
        pendingBindWidgetId = widgetId
        pendingBindProvider = providerInfo

        if (mgr.bindAppWidgetIdIfAllowed(widgetId, providerInfo.provider)) {
            finalizeWidgetBinding(widgetId, providerInfo)
        } else {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, providerInfo.provider)
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_BIND_SIBIONICS_WIDGET)
        }
    }

    private fun launchInstalledSibionicsApp() {
        val settings = GlucoseRepository.getSettings(this)
        val candidates = buildList {
            if (settings.customPackageName.isNotBlank()) add(settings.customPackageName.trim())
            addAll(SibionicsNotificationParser.KNOWN_SIBIONICS_PACKAGES)
        }
        for (pkg in candidates) {
            val launchIntent = packageManager.getLaunchIntentForPackage(pkg)
            if (launchIntent != null) {
                startActivity(launchIntent)
                return
            }
        }
        Toast.makeText(
            this,
            "Could not auto-find SIBIONICS package — enter its package name in Settings or open SIBIONICS manually.",
            Toast.LENGTH_LONG
        ).show()
    }

    private fun runFullPhoneDiagnosticScan() {
        val detectedPkgs = detectInstalledSibionicsAppsWithPackages()
        val sibWidgets = SibionicsWidgetHostBridge.findSibionicsWidgetProviders(this)
        val a11yOn = SibionicsAccessibilityService.isAccessibilityServiceEnabled(this)
        val notifOn = SibionicsNotificationListenerService.isNotificationAccessGranted(this)

        GlucoseRepository.appendDebugLog(
            this,
            "Scan: Apps=${detectedPkgs.ifEmpty { listOf("none in standard list") }.joinToString()} | " +
                "SibWidgets=${sibWidgets.size} | ScreenReader=$a11yOn | NotifReader=$notifOn"
        )
        SibionicsNotificationListenerService.instance?.scanActiveNotifications(verboseDiagnostic = true)
        SibionicsAccessibilityService.instance?.inspectVisibleWindows(force = true)
        SibionicsWidgetHostBridge.startListeningAndAttach(this)
        refreshPermissionBadges()
        refreshDashboard()
        Toast.makeText(this, "Diagnostic scan complete — see log below", Toast.LENGTH_SHORT).show()
    }

    private fun loadSettingsIntoForm() {
        val s = GlucoseRepository.getSettings(this)
        findViewById<RadioButton>(R.id.rb_mgdl).isChecked = (s.unit == GlucoseUnit.MG_DL)
        findViewById<RadioButton>(R.id.rb_mmol).isChecked = (s.unit == GlucoseUnit.MMOL_L)
        findViewById<SwitchCompat>(R.id.sw_lock_card).isChecked = s.lockScreenCardEnabled
        findViewById<SwitchCompat>(R.id.sw_alerts).isChecked = s.alertsEnabled
        findViewById<EditText>(R.id.et_low_threshold).setText(s.lowThresholdMgdl.toString())
        findViewById<EditText>(R.id.et_high_threshold).setText(s.highThresholdMgdl.toString())
        findViewById<EditText>(R.id.et_custom_package).setText(s.customPackageName)
    }

    private fun saveFormSettings() {
        val current = GlucoseRepository.getSettings(this)
        val unit = if (findViewById<RadioButton>(R.id.rb_mmol).isChecked) {
            GlucoseUnit.MMOL_L
        } else {
            GlucoseUnit.MG_DL
        }
        val low = findViewById<EditText>(R.id.et_low_threshold).text.toString().toIntOrNull() ?: 70
        val high = findViewById<EditText>(R.id.et_high_threshold).text.toString().toIntOrNull() ?: 180
        val lockCard = findViewById<SwitchCompat>(R.id.sw_lock_card).isChecked
        val alerts = findViewById<SwitchCompat>(R.id.sw_alerts).isChecked
        val customPkg = findViewById<EditText>(R.id.et_custom_package).text.toString().trim()

        val updated = current.copy(
            unit = unit,
            lowThresholdMgdl = low,
            highThresholdMgdl = high,
            lockScreenCardEnabled = lockCard,
            alertsEnabled = alerts,
            customPackageName = customPkg
        )
        GlucoseRepository.saveSettings(this, updated)
        refreshPermissionBadges()
        refreshDashboard()
        Toast.makeText(this, "Settings saved & widgets updated!", Toast.LENGTH_SHORT).show()
    }

    private fun simulateReading(mgdl: Int, trend: GlucoseTrend) {
        val prev = GlucoseRepository.getLatestReading(this)
        val reading = GlucoseReading(
            mgdl = mgdl,
            timestampMs = System.currentTimeMillis(),
            trend = trend,
            deltaMgdl = prev?.let { mgdl - it.mgdl } ?: 3,
            ratePerMin = when (trend) {
                GlucoseTrend.SINGLE_UP -> 2.3
                GlucoseTrend.FORTY_FIVE_UP -> 1.4
                GlucoseTrend.FORTY_FIVE_DOWN -> -1.5
                else -> 0.2
            },
            sourcePackage = "Simulator (SIBIONICS Test)",
            rawText = "$mgdl mg/dL ${trend.arrow}"
        )
        GlucoseRepository.recordReading(this, reading, forceAccept = true)
        refreshDashboard()
        Toast.makeText(
            this,
            "Simulated $mgdl ${trend.arrow} — check your Lock Screen & Widget!",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun refreshPermissionBadges() {
        val settings = GlucoseRepository.getSettings(this)

        val detectedTv = findViewById<TextView>(R.id.tv_detected_sibionics)
        val detectedApps = detectInstalledSibionicsAppsWithPackages()
        if (detectedApps.isNotEmpty()) {
            detectedTv.text = "Detected: ${detectedApps.joinToString(", ")}"
            detectedTv.setTextColor(Color.parseColor("#10B981"))
        } else {
            detectedTv.text = "Ready for SIBIONICS GS1 / GS3 / Companion"
            detectedTv.setTextColor(Color.parseColor("#38BDF8"))
        }

        // Engine A status (Widget Bridge)
        val widgetTv = findViewById<TextView>(R.id.tv_widget_bridge_status)
        val sibProviders = SibionicsWidgetHostBridge.findSibionicsWidgetProviders(this)
        if (settings.boundWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            widgetTv.text = "A. 24/7 Widget Bridge: CONNECTED (${settings.boundWidgetProvider})"
            widgetTv.setTextColor(Color.parseColor("#10B981"))
        } else if (sibProviders.isNotEmpty()) {
            widgetTv.text = "A. 24/7 Widget Bridge: SIBIONICS WIDGET FOUND! Tap below to connect"
            widgetTv.setTextColor(Color.parseColor("#38BDF8"))
        } else {
            widgetTv.text = "A. 24/7 Widget Bridge: No widget in your SIBIONICS APK (Use Engine B below)"
            widgetTv.setTextColor(Color.parseColor("#94A3B8"))
        }

        // Engine B status (Accessibility Live Screen Reader)
        val a11yGranted = SibionicsAccessibilityService.isAccessibilityServiceEnabled(this)
        val a11yTv = findViewById<TextView>(R.id.tv_accessibility_status)
        if (a11yGranted) {
            a11yTv.text = "B. Live SIBIONICS Screen Reader: CONNECTED & READING UI"
            a11yTv.setTextColor(Color.parseColor("#10B981"))
        } else {
            a11yTv.text = "B. Live SIBIONICS Screen Reader: TAP BELOW TO ENABLE (Recommended)"
            a11yTv.setTextColor(Color.parseColor("#F59E0B"))
        }

        // Engine C status (Notification & Alarm Listener)
        val listenerGranted = SibionicsNotificationListenerService.isNotificationAccessGranted(this)
        val statusTv = findViewById<TextView>(R.id.tv_perm_listener_status)
        if (listenerGranted) {
            statusTv.text = "C. Notification & Alarm Reader: CONNECTED"
            statusTv.setTextColor(Color.parseColor("#10B981"))
        } else {
            statusTv.text = "C. Notification & Alarm Reader: Not enabled (optional)"
            statusTv.setTextColor(Color.parseColor("#94A3B8"))
        }

        // Lock-Screen Card Notification status
        val lockNotifTv = findViewById<TextView>(R.id.tv_lockscreen_notif_status)
        val postGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val appNotifsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        LockScreenMonitorService.ensureChannel(this)
        val channel = nm.getNotificationChannel(LockScreenMonitorService.CHANNEL_ID)
        val channelBlocked = channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE
        val channelHiddenOnLock = channel?.lockscreenVisibility == Notification.VISIBILITY_SECRET

        when {
            !settings.lockScreenCardEnabled -> {
                lockNotifTv.text = "Lock-Screen Card: TURNED OFF in Settings below"
                lockNotifTv.setTextColor(Color.parseColor("#F59E0B"))
            }
            !postGranted || !appNotifsEnabled -> {
                lockNotifTv.text = "Lock-Screen Card: BLOCKED — Tap 'Lock-Screen Card Settings' to allow"
                lockNotifTv.setTextColor(Color.parseColor("#EF4444"))
            }
            channelBlocked || channelHiddenOnLock -> {
                lockNotifTv.text = "Lock-Screen Card: HIDDEN ON LOCK SCREEN — Tap below to show"
                lockNotifTv.setTextColor(Color.parseColor("#F59E0B"))
            }
            else -> {
                lockNotifTv.text = "Lock-Screen Card: ACTIVE & PUBLIC ON LOCK SCREEN"
                lockNotifTv.setTextColor(Color.parseColor("#10B981"))
            }
        }
    }

    private fun detectInstalledSibionicsAppsWithPackages(): List<String> {
        val found = mutableListOf<String>()
        val labels = mapOf(
            "com.sisensing.sijoy" to "SIBIONICS GS1",
            "com.sisensing.gs1eco.seas" to "SIBIONICS GS1 ECO",
            "com.sisensing.gs3" to "SIBIONICS GS3",
            "com.sisensing.vsibionics" to "SIBIONICS.V",
            "com.sisensing.companion.seas" to "SiBionics Companion",
            "com.sisensing.eco" to "SiSensing Eco",
            "com.sisensing.sibionics" to "SIBIONICS"
        )
        for (pkg in SibionicsNotificationParser.KNOWN_SIBIONICS_PACKAGES) {
            val info = runCatching { packageManager.getPackageInfo(pkg, 0) }.getOrNull()
            if (info != null) {
                val ver = info.versionName ?: ""
                found.add("${labels[pkg] ?: pkg} ($ver)".trim())
            }
        }
        return found
    }

    private fun refreshDashboard() {
        val settings = GlucoseRepository.getSettings(this)
        val latest = GlucoseRepository.getLatestReading(this)
        val history24h = GlucoseRepository.getHistory(this)
        val history3h = GlucoseRepository.getHistory(this, maxAgeMs = 3 * 60 * 60_000L)

        val valueTv = findViewById<TextView>(R.id.tv_hero_value)
        val arrowTv = findViewById<TextView>(R.id.tv_hero_arrow)
        val deltaTv = findViewById<TextView>(R.id.tv_hero_delta)
        val unitTv = findViewById<TextView>(R.id.tv_hero_unit)
        val badgeTv = findViewById<TextView>(R.id.tv_hero_badge)
        val updatedTv = findViewById<TextView>(R.id.tv_hero_updated)
        val sourceTv = findViewById<TextView>(R.id.tv_hero_source)
        val chartIv = findViewById<ImageView>(R.id.iv_hero_sparkline)

        unitTv.text = settings.unit.label

        if (latest == null) {
            valueTv.text = "--"
            arrowTv.text = "•"
            arrowTv.setTextColor(Color.parseColor("#64748B"))
            deltaTv.text = "Delta --"
            badgeTv.text = "WAITING"
            badgeTv.setTextColor(Color.parseColor("#38BDF8"))
            sourceTv.text = "LIVE BLOOD GLUCOSE"
            updatedTv.text = "Enable Screen Reader (or Widget Bridge), then tap 'Open SIBIONICS'"
        } else {
            val stale = latest.isStale()
            val status = latest.evaluateStatus(settings)
            val accent = if (stale) Color.parseColor("#64748B") else status.colorArgb

            valueTv.text = settings.unit.formatValue(latest.mgdl)
            arrowTv.text = latest.trend.arrow
            arrowTv.setTextColor(accent)
            deltaTv.text = "Delta ${settings.unit.formatDelta(latest.deltaMgdl)}"
            badgeTv.text = if (stale) "STALE" else status.badgeText
            badgeTv.setTextColor(accent)
            sourceTv.text = "SOURCE: ${latest.sourcePackage.uppercase()}"
            updatedTv.text = "${latest.trend.description} • Updated ${latest.ageLabel()}"
        }

        chartIv.setImageBitmap(
            GlucoseChartRenderer.renderSparklineBitmap(
                readings = history3h,
                settings = settings,
                widthPx = 620,
                heightPx = 200
            )
        )

        val tirTv = findViewById<TextView>(R.id.tv_stat_tir)
        val avgTv = findViewById<TextView>(R.id.tv_stat_avg)
        if (history24h.isEmpty()) {
            tirTv.text = "24h Time in Range: --%"
            avgTv.text = "24h Avg: --"
        } else {
            val inRangeCount = history24h.count {
                it.mgdl in settings.lowThresholdMgdl..settings.highThresholdMgdl
            }
            val tirPct = ((inRangeCount * 100.0) / history24h.size).roundToInt()
            val avgMgdl = history24h.map { it.mgdl }.average().roundToInt()
            tirTv.text = "24h Time in Range: $tirPct%"
            avgTv.text = "24h Avg: ${settings.unit.formatValue(avgMgdl)} ${settings.unit.label}"
        }

        findViewById<TextView>(R.id.tv_debug_log).text = GlucoseRepository.getDebugLog(this)
    }

    companion object {
        private const val REQ_POST_NOTIFICATIONS = 501
        private const val REQ_BIND_SIBIONICS_WIDGET = 502
        private const val REQ_CONFIGURE_SIBIONICS_WIDGET = 503
    }
}
