package com.sibionics.lockwidget.service

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.drawable.IconCompat
import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.GlucoseUnit
import com.sibionics.lockwidget.model.UserSettings

object GlucoseChartRenderer {

    /**
     * Renders the exact blood glucose number (e.g. "118" or "6.5") into a crisp monochrome
     * status-bar / Always-On Display bitmap icon so the reading is visible at the top of
     * the locked screen even when notifications are collapsed.
     */
    fun createStatusBarNumberIcon(mgdl: Int?, unit: GlucoseUnit): IconCompat {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val text = if (mgdl == null) "--" else unit.formatValue(mgdl)
        val condensedBold = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
            typeface = condensedBold
            // Slight horizontal compression for 3-4 chars lets digits stay tall and bold
            textScaleX = when {
                text.length <= 2 -> 1.0f
                text.length == 3 -> 0.88f
                else -> 0.78f
            }
        }

        val maxW = size - 4f
        val maxH = size - 8f
        val bounds = android.graphics.Rect()
        var textSize = 96f
        while (textSize > 36f) {
            paint.textSize = textSize
            paint.getTextBounds(text, 0, text.length, bounds)
            if (bounds.width() <= maxW && bounds.height() <= maxH) {
                break
            }
            textSize -= 2f
        }

        // Center using exact inked glyph bounds (not font ascent/descent) so digits fill the header icon
        val xPos = (size / 2f) - bounds.exactCenterX()
        val yPos = (size / 2f) - bounds.exactCenterY()
        canvas.drawText(text, xPos, yPos, paint)

        return IconCompat.createWithBitmap(bmp)
    }

    /**
     * Renders a sleek 3-hour glucose trend sparkline with target-range band and color-coded points
     * for the Home/Lock Screen AppWidget and Dashboard.
     */
    fun renderSparklineBitmap(
        readings: List<GlucoseReading>,
        settings: UserSettings,
        widthPx: Int = 520,
        heightPx: Int = 160
    ): Bitmap {
        val bmp = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val padLeft = 14f
        val padRight = 14f
        val padTop = 14f
        val padBottom = 14f
        val plotW = widthPx - padLeft - padRight
        val plotH = heightPx - padTop - padBottom

        val now = readings.maxOfOrNull { it.timestampMs } ?: System.currentTimeMillis()
        val windowMs = 3 * 60 * 60_000L // 3 hours
        val startMs = now - windowMs
        val windowPoints = readings.filter { it.timestampMs >= startMs }.sortedBy { it.timestampMs }

        val minData = windowPoints.minOfOrNull { it.mgdl } ?: 70
        val maxData = windowPoints.maxOfOrNull { it.mgdl } ?: 180
        val minMgdl = minOf(50, settings.lowThresholdMgdl - 15, minData - 12).coerceAtLeast(35)
        val maxMgdl = maxOf(220, settings.highThresholdMgdl + 25, maxData + 15).coerceAtMost(410)
        val span = (maxMgdl - minMgdl).coerceAtLeast(60).toFloat()

        fun yFor(mgdl: Int): Float {
            val clamped = mgdl.coerceIn(minMgdl, maxMgdl)
            val norm = (clamped - minMgdl) / span
            return padTop + plotH * (1f - norm)
        }

        fun xFor(ts: Long): Float {
            val norm = ((ts - startMs).toFloat() / windowMs.toFloat()).coerceIn(0f, 1f)
            return padLeft + plotW * norm
        }

        // Target in-range shaded band (e.g., 70..180 mg/dL)
        val yHigh = yFor(settings.highThresholdMgdl)
        val yLow = yFor(settings.lowThresholdMgdl)
        val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(32, 16, 185, 129) // Subtle emerald target zone
            style = Paint.Style.FILL
        }
        canvas.drawRoundRect(RectF(padLeft, yHigh, padLeft + plotW, yLow), 8f, 8f, bandPaint)

        // Dashed threshold lines
        val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f)
        }
        dashPaint.color = Color.argb(110, 245, 158, 11)
        canvas.drawLine(padLeft, yHigh, padLeft + plotW, yHigh, dashPaint)

        dashPaint.color = Color.argb(110, 239, 68, 68)
        canvas.drawLine(padLeft, yLow, padLeft + plotW, yLow, dashPaint)

        if (windowPoints.isEmpty()) {
            val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(140, 148, 163, 184)
                textSize = 22f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(
                "Waiting for live SIBIONICS readings...",
                widthPx / 2f,
                heightPx / 2f + 7f,
                emptyPaint
            )
            return bmp
        }

        val latestColor = windowPoints.last().evaluateStatus(settings).colorArgb

        // Smooth connecting path & soft area gradient under curve
        if (windowPoints.size >= 2) {
            val linePath = Path()
            val fillPath = Path()
            windowPoints.forEachIndexed { idx, pt ->
                val x = xFor(pt.timestampMs)
                val y = yFor(pt.mgdl)
                if (idx == 0) {
                    linePath.moveTo(x, y)
                    fillPath.moveTo(x, padTop + plotH)
                    fillPath.lineTo(x, y)
                } else {
                    linePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            val lastX = xFor(windowPoints.last().timestampMs)
            fillPath.lineTo(lastX, padTop + plotH)
            fillPath.close()

            val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                shader = LinearGradient(
                    0f,
                    padTop,
                    0f,
                    padTop + plotH,
                    Color.argb(72, Color.red(latestColor), Color.green(latestColor), Color.blue(latestColor)),
                    Color.argb(0, Color.red(latestColor), Color.green(latestColor), Color.blue(latestColor)),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawPath(fillPath, areaPaint)

            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = latestColor
                style = Paint.Style.STROKE
                strokeWidth = 4.2f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawPath(linePath, strokePaint)
        }

        // Individual reading dots + glowing latest dot
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        for (i in windowPoints.indices) {
            val pt = windowPoints[i]
            val x = xFor(pt.timestampMs)
            val y = yFor(pt.mgdl)
            val c = pt.evaluateStatus(settings).colorArgb
            if (i == windowPoints.lastIndex) {
                dotPaint.color = Color.argb(85, Color.red(c), Color.green(c), Color.blue(c))
                canvas.drawCircle(x, y, 12f, dotPaint)
                dotPaint.color = Color.WHITE
                canvas.drawCircle(x, y, 6.5f, dotPaint)
                dotPaint.color = c
                canvas.drawCircle(x, y, 4.5f, dotPaint)
            } else {
                dotPaint.color = c
                canvas.drawCircle(x, y, 3.2f, dotPaint)
            }
        }

        return bmp
    }
}
