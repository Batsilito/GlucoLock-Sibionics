package com.sibionics.lockwidget.model

import java.util.Locale
import kotlin.math.roundToInt

enum class GlucoseUnit(val label: String) {
    MG_DL("mg/dL"),
    MMOL_L("mmol/L");

    fun formatValue(mgdl: Int): String {
        if (mgdl <= 39) return "LO"
        if (mgdl >= 401) return "HI"
        return when (this) {
            MG_DL -> mgdl.toString()
            MMOL_L -> String.format(Locale.US, "%.1f", mgdl / MMOL_FACTOR)
        }
    }

    fun formatDelta(deltaMgdl: Int?): String {
        if (deltaMgdl == null) return "--"
        return when (this) {
            MG_DL -> if (deltaMgdl >= 0) "+$deltaMgdl" else "$deltaMgdl"
            MMOL_L -> {
                val deltaMmol = deltaMgdl / MMOL_FACTOR
                String.format(Locale.US, "%+.1f", deltaMmol)
            }
        }
    }

    companion object {
        const val MMOL_FACTOR = 18.0182

        fun mmolToMgdl(mmol: Double): Int = (mmol * MMOL_FACTOR).roundToInt()
    }
}

enum class GlucoseTrend(val arrow: String, val description: String) {
    DOUBLE_UP("↑↑", "Rising rapidly"),
    SINGLE_UP("↑", "Rising"),
    FORTY_FIVE_UP("↗", "Rising slowly"),
    FLAT("→", "Steady"),
    FORTY_FIVE_DOWN("↘", "Falling slowly"),
    SINGLE_DOWN("↓", "Falling"),
    DOUBLE_DOWN("↓↓", "Falling rapidly"),
    UNKNOWN("•", "Measuring trend");

    companion object {
        fun fromRatePerMinute(rateMgdlPerMin: Double): GlucoseTrend {
            return when {
                rateMgdlPerMin >= 3.0 -> DOUBLE_UP
                rateMgdlPerMin >= 2.0 -> SINGLE_UP
                rateMgdlPerMin >= 1.0 -> FORTY_FIVE_UP
                rateMgdlPerMin > -1.0 -> FLAT
                rateMgdlPerMin > -2.0 -> FORTY_FIVE_DOWN
                rateMgdlPerMin > -3.0 -> SINGLE_DOWN
                else -> DOUBLE_DOWN
            }
        }
    }
}

enum class GlucoseRangeStatus(val badgeText: String, val colorArgb: Int) {
    URGENT_LOW("URGENT LOW", 0xFFDC2626.toInt()),
    LOW("LOW", 0xFFEF4444.toInt()),
    IN_RANGE("IN RANGE", 0xFF10B981.toInt()),
    HIGH("HIGH", 0xFFF59E0B.toInt()),
    URGENT_HIGH("URGENT HIGH", 0xFFF97316.toInt())
}

data class UserSettings(
    val unit: GlucoseUnit = GlucoseUnit.MG_DL,
    val urgentLowMgdl: Int = 54,
    val lowThresholdMgdl: Int = 70,
    val highThresholdMgdl: Int = 180,
    val urgentHighMgdl: Int = 250,
    val lockScreenCardEnabled: Boolean = true,
    val alertsEnabled: Boolean = true,
    val matchAllSisensing: Boolean = true,
    val customPackageName: String = "",
    val snoozeUntilMs: Long = 0L,
    val boundWidgetId: Int = -1,
    val boundWidgetProvider: String = ""
)

data class GlucoseReading(
    val mgdl: Int,
    val timestampMs: Long,
    val trend: GlucoseTrend,
    val deltaMgdl: Int? = null,
    val ratePerMin: Double? = null,
    val sourcePackage: String = "com.sisensing.sijoy",
    val rawText: String = ""
) {
    fun isStale(nowMs: Long = System.currentTimeMillis()): Boolean {
        return (nowMs - timestampMs) > STALE_THRESHOLD_MS
    }

    fun minutesAgo(nowMs: Long = System.currentTimeMillis()): Long {
        return ((nowMs - timestampMs).coerceAtLeast(0L)) / 60_000L
    }

    fun ageLabel(nowMs: Long = System.currentTimeMillis()): String {
        val mins = minutesAgo(nowMs)
        return when {
            mins <= 0L -> "Just now"
            mins == 1L -> "1 min ago"
            mins < 60L -> "$mins min ago"
            else -> "${mins / 60L}h ${mins % 60L}m ago"
        }
    }

    fun evaluateStatus(settings: UserSettings): GlucoseRangeStatus {
        return when {
            mgdl <= settings.urgentLowMgdl -> GlucoseRangeStatus.URGENT_LOW
            mgdl < settings.lowThresholdMgdl -> GlucoseRangeStatus.LOW
            mgdl >= settings.urgentHighMgdl -> GlucoseRangeStatus.URGENT_HIGH
            mgdl > settings.highThresholdMgdl -> GlucoseRangeStatus.HIGH
            else -> GlucoseRangeStatus.IN_RANGE
        }
    }

    companion object {
        const val STALE_THRESHOLD_MS = 15 * 60_000L
    }
}
