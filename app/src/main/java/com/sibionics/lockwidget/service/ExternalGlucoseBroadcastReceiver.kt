package com.sibionics.lockwidget.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.GlucoseTrend
import kotlin.math.roundToInt

class ExternalGlucoseBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return

        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                GlucoseRepository.dispatchOutputs(context, evaluateAlerts = false)
            }

            AlertManager.ACTION_SNOOZE_ALERTS -> {
                GlucoseRepository.snoozeAlerts(context, durationMinutes = 30)
                AlertManager.dismissActiveAlert(context)
            }

            // Interop with Juggluco / GlucoDataHandler broadcasts if also installed
            "glucodata.Minute" -> {
                val mgdl = intent.getIntExtra("glucodata.Minute.mgdl", -1)
                if (mgdl in 35..500) {
                    val rate = intent.getFloatExtra("glucodata.Minute.Rate", Float.NaN)
                    val time = intent.getLongExtra("glucodata.Minute.Time", System.currentTimeMillis())
                    val trend = if (!rate.isNaN()) {
                        GlucoseTrend.fromRatePerMinute(rate.toDouble())
                    } else {
                        GlucoseTrend.FLAT
                    }
                    val prev = GlucoseRepository.getLatestReading(context)
                    val reading = GlucoseReading(
                        mgdl = mgdl,
                        timestampMs = time,
                        trend = trend,
                        deltaMgdl = prev?.let { mgdl - it.mgdl },
                        ratePerMin = if (!rate.isNaN()) rate.toDouble() else null,
                        sourcePackage = "Juggluco Broadcast",
                        rawText = "glucodata.Minute ($mgdl mg/dL)"
                    )
                    GlucoseRepository.recordReading(context, reading)
                }
            }

            // Interop with xDrip+ local broadcast
            "com.eveningoutpost.dexdrip.BgEstimate" -> {
                val estimate = intent.getDoubleExtra("com.eveningoutpost.dexdrip.Extras.BgEstimate", -1.0)
                if (estimate in 35.0..500.0) {
                    val mgdl = estimate.roundToInt()
                    val slope = intent.getDoubleExtra("com.eveningoutpost.dexdrip.Extras.BgSlope", Double.NaN)
                    val ratePerMin = if (!slope.isNaN()) slope * 60_000.0 else null
                    val time = intent.getLongExtra("com.eveningoutpost.dexdrip.Extras.Time", System.currentTimeMillis())
                    val prev = GlucoseRepository.getLatestReading(context)
                    val reading = GlucoseReading(
                        mgdl = mgdl,
                        timestampMs = time,
                        trend = ratePerMin?.let { GlucoseTrend.fromRatePerMinute(it) } ?: GlucoseTrend.FLAT,
                        deltaMgdl = prev?.let { mgdl - it.mgdl },
                        ratePerMin = ratePerMin,
                        sourcePackage = "xDrip Broadcast",
                        rawText = "BgEstimate ($mgdl mg/dL)"
                    )
                    GlucoseRepository.recordReading(context, reading)
                }
            }
        }
    }
}
