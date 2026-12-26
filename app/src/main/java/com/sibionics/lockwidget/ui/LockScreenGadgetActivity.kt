package com.sibionics.lockwidget.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.sibionics.lockwidget.R
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.service.GlucoseChartRenderer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LockScreenGadgetActivity : AppCompatActivity() {

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            renderLatestState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }

        setContentView(R.layout.activity_lockscreen_gadget)

        findViewById<Button>(R.id.btn_close_lock_gadget).setOnClickListener {
            finish()
        }

        renderLatestState()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            updateReceiver,
            IntentFilter(GlucoseRepository.ACTION_GLUCOSE_UPDATED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        renderLatestState()
    }

    override fun onStop() {
        unregisterReceiver(updateReceiver)
        super.onStop()
    }

    private fun renderLatestState() {
        val settings = GlucoseRepository.getSettings(this)
        val reading = GlucoseRepository.getLatestReading(this)
        val history = GlucoseRepository.getHistory(this, maxAgeMs = 3 * 60 * 60_000L)

        findViewById<TextView>(R.id.lock_clock_text).text =
            SimpleDateFormat("EEE, HH:mm", Locale.getDefault()).format(Date())

        val badgeTv = findViewById<TextView>(R.id.lock_range_badge)
        val numTv = findViewById<TextView>(R.id.lock_glucose_number)
        val arrowTv = findViewById<TextView>(R.id.lock_trend_arrow)
        val unitDeltaTv = findViewById<TextView>(R.id.lock_unit_delta)
        val ageTv = findViewById<TextView>(R.id.lock_age_text)
        val chartIv = findViewById<ImageView>(R.id.lock_sparkline_image)

        if (reading == null) {
            val gray = Color.parseColor("#64748B")
            badgeTv.text = "WAITING FOR SIBIONICS"
            badgeTv.setTextColor(gray)
            numTv.text = "--"
            arrowTv.text = "•"
            arrowTv.setTextColor(gray)
            unitDeltaTv.text = settings.unit.label
            ageTv.text = "Make sure Notification Access is enabled in GlucoLock"
        } else {
            val stale = reading.isStale()
            val status = reading.evaluateStatus(settings)
            val accent = if (stale) Color.parseColor("#64748B") else status.colorArgb

            badgeTv.text = if (stale) "STALE READING" else status.badgeText
            badgeTv.setTextColor(accent)
            numTv.text = settings.unit.formatValue(reading.mgdl)
            arrowTv.text = reading.trend.arrow
            arrowTv.setTextColor(accent)
            val deltaStr = settings.unit.formatDelta(reading.deltaMgdl)
            unitDeltaTv.text = "${settings.unit.label}   •   Delta $deltaStr"
            ageTv.text = "${reading.trend.description}  •  Updated ${reading.ageLabel()}"
        }

        chartIv.setImageBitmap(
            GlucoseChartRenderer.renderSparklineBitmap(
                readings = history,
                settings = settings,
                widthPx = 640,
                heightPx = 220
            )
        )
    }
}
