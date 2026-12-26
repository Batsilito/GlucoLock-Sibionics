package com.sibionics.lockwidget.parser

import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.GlucoseTrend
import com.sibionics.lockwidget.model.GlucoseUnit
import com.sibionics.lockwidget.model.UserSettings
import kotlin.math.abs

object SibionicsNotificationParser {

    val KNOWN_SIBIONICS_PACKAGES = setOf(
        "com.sisensing.sijoy",           // SIBIONICS / SIBIONICS GS1 (Global / EU / MENA / Egypt)
        "com.sisensing.gs1eco.seas",     // SIBIONICS GS1 ECO (MENA / Global)
        "com.sisensing.gs3",             // SIBIONICS GS3
        "com.sisensing.vsibionics",      // SIBIONICS.V
        "com.sisensing.companion.seas",  // SiBionics Companion
        "com.sisensing.eco",             // SiSensing Eco
        "com.sisensing.sibionics"        // Regional SIBIONICS package
    )

    private val CLOCK_TIME_REGEX = Regex("""\b\d{1,2}:\d{2}(:\d{2})?\s*(AM|PM|am|pm)?\b""")
    private val DATE_REGEX = Regex("""\b\d{1,4}[/-]\d{1,2}[/-]\d{1,4}\b""")
    private val PERCENT_REGEX = Regex("""\b\d+(?:[.,]\d+)?\s*%""")
    private val DURATION_OR_META_REGEX = Regex(
        """\b\d+(?:[.,]\d+)?\s*(?:min|mins|minute|minutes|sec|hr|hrs|hour|hours|day|days|U|IU|IE|دقيقة|دقائق|ساعة|يوم|أيام)(?=\s|$|[.,;•|)])""",
        RegexOption.IGNORE_CASE
    )
    private val NUMBER_TOKEN_REGEX = Regex("""(?<![:\d/.\-A-Za-z])(\d{1,3}(?:[.,]\d{1,2})?)(?![:\d/%A-Za-z])""")
    private val EXPLICIT_LO_REGEX = Regex("""(?:^|\s|[(:])(?:LO|≤\s*40|<\s*40|≤\s*2\.2|<\s*2\.2)(?:\s|$|[):])""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_HI_REGEX = Regex("""(?:^|\s|[(:])(?:HI|≥\s*400|>\s*400|≥\s*22\.2|>\s*22\.2)(?:\s|$|[):])""", RegexOption.IGNORE_CASE)

    data class ParsedPayload(
        val mgdl: Int,
        val trend: GlucoseTrend,
        val normalizedSample: String
    )

    fun isTargetPackage(packageName: String, settings: UserSettings): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        if (KNOWN_SIBIONICS_PACKAGES.contains(pkg)) return true
        if (settings.matchAllSisensing && (
                pkg.contains("sisensing", ignoreCase = true) ||
                    pkg.contains("sibionics", ignoreCase = true) ||
                    pkg.contains("sijoy", ignoreCase = true)
                )
        ) {
            return true
        }
        val custom = settings.customPackageName.trim()
        if (custom.isNotEmpty() && pkg.equals(custom, ignoreCase = true)) {
            return true
        }
        return false
    }

    /**
     * Parses a list of text segments extracted from a SIBIONICS notification
     * (covering both standard Notification.extras and custom RemoteViews TextViews).
     */
    fun parseSegments(segments: List<String>, packageName: String = ""): ParsedPayload? {
        val cleanedSegments = segments
            .map { normalizeText(it) }
            .filter { it.isNotBlank() }

        if (cleanedSegments.isEmpty()) return null

        val joined = cleanedSegments.joinToString(" | ")
        val lowerJoined = joined.lowercase()

        val explicitMmol = lowerJoined.contains("mmol") ||
            lowerJoined.contains("مليمول") ||
            packageName.contains("mmol", ignoreCase = true)
        val explicitMgdl = lowerJoined.contains("mg/d") ||
            lowerJoined.contains("mgdl") ||
            lowerJoined.contains("ملجم")

        val detectedTrend = extractTrend(joined)

        if (EXPLICIT_LO_REGEX.containsMatchIn(joined) && (explicitMgdl || explicitMmol || cleanedSegments.any { it.equals("LO", true) })) {
            return ParsedPayload(mgdl = 39, trend = detectedTrend, normalizedSample = joined)
        }
        if (EXPLICIT_HI_REGEX.containsMatchIn(joined) && (explicitMgdl || explicitMmol || cleanedSegments.any { it.equals("HI", true) })) {
            return ParsedPayload(mgdl = 401, trend = detectedTrend, normalizedSample = joined)
        }

        // Scrub timestamps, dates, battery %, sensor remaining days, and insulin units before extracting numbers
        val scrubbedSegments = cleanedSegments.map { seg ->
            seg.replace(CLOCK_TIME_REGEX, " ")
                .replace(DATE_REGEX, " ")
                .replace(PERCENT_REGEX, " ")
                .replace(DURATION_OR_META_REGEX, " ")
                .replace("≤", " ")
                .replace("≥", " ")
        }

        // Prefer numbers that sit right next to a glucose unit first, then standalone reading views
        val prioritizedCandidates = mutableListOf<Pair<Int, Int>>() // (priority, mgdl)

        for (rawSeg in scrubbedSegments) {
            val segHasUnit = rawSeg.contains("mmol", true) ||
                rawSeg.contains("mg/d", true) ||
                rawSeg.contains("ملجم") ||
                rawSeg.contains("مليمول")

            val matches = NUMBER_TOKEN_REGEX.findAll(rawSeg).toList()
            for (match in matches) {
                val token = match.groupValues[1].replace(',', '.')
                val mgdl = interpretTokenAsMgdl(token, explicitMmol, explicitMgdl) ?: continue
                val isStandaloneNumber = rawSeg.replace(match.value, "")
                    .replace("mg/dL", "", true)
                    .replace("mmol/L", "", true)
                    .trim { it.isWhitespace() || isArrowChar(it) }
                    .isEmpty()

                val priority = when {
                    segHasUnit && isStandaloneNumber -> 4
                    segHasUnit -> 3
                    isStandaloneNumber -> 2
                    else -> 1
                }
                prioritizedCandidates.add(priority to mgdl)
            }
        }

        val best = prioritizedCandidates.maxByOrNull { it.first } ?: return null
        return ParsedPayload(
            mgdl = best.second,
            trend = detectedTrend,
            normalizedSample = joined.take(180)
        )
    }

    private fun interpretTokenAsMgdl(
        token: String,
        explicitMmol: Boolean,
        explicitMgdl: Boolean
    ): Int? {
        val hasDecimal = token.contains('.')
        if (hasDecimal) {
            val value = token.toDoubleOrNull() ?: return null
            // Decimal values in 1.8..27.8 are mmol/L unless explicit mg/dL with e.g. 115.0
            if (!explicitMgdl && value in 1.8..28.0) {
                return GlucoseUnit.mmolToMgdl(value).coerceIn(39, 401)
            }
            if (explicitMgdl && value in 35.0..500.0) {
                return value.toInt().coerceIn(39, 401)
            }
            return null
        } else {
            val intVal = token.toIntOrNull() ?: return null
            if (explicitMmol && !explicitMgdl && intVal in 2..28) {
                return GlucoseUnit.mmolToMgdl(intVal.toDouble()).coerceIn(39, 401)
            }
            if (!explicitMmol && intVal in 38..450) {
                return intVal.coerceIn(39, 401)
            }
            return null
        }
    }

    fun extractTrend(text: String): GlucoseTrend {
        return when {
            text.contains("↑↑") || text.contains("⇈") || text.contains("⏫") -> GlucoseTrend.DOUBLE_UP
            text.contains("↓↓") || text.contains("⇊") || text.contains("⏬") -> GlucoseTrend.DOUBLE_DOWN
            text.contains("↗") || text.contains("⬈") || text.contains("➚") -> GlucoseTrend.FORTY_FIVE_UP
            text.contains("↘") || text.contains("⬊") || text.contains("➘") -> GlucoseTrend.FORTY_FIVE_DOWN
            text.contains("↑") || text.contains("⬆") || text.contains("⇡") -> GlucoseTrend.SINGLE_UP
            text.contains("↓") || text.contains("⬇") || text.contains("⇣") -> GlucoseTrend.SINGLE_DOWN
            text.contains("→") || text.contains("➡") || text.contains("➔") || text.contains("⟶") -> GlucoseTrend.FLAT
            text.contains("rising rapidly", ignoreCase = true) ||
                text.contains("rapidly rising", ignoreCase = true) ||
                text.contains("يرتفع بسرعة") -> GlucoseTrend.DOUBLE_UP
            text.contains("falling rapidly", ignoreCase = true) ||
                text.contains("rapidly falling", ignoreCase = true) ||
                text.contains("ينخفض بسرعة") -> GlucoseTrend.DOUBLE_DOWN
            text.contains("rising slowly", ignoreCase = true) ||
                text.contains("slowly rising", ignoreCase = true) ||
                text.contains("يرتفع ببطء") -> GlucoseTrend.FORTY_FIVE_UP
            text.contains("falling slowly", ignoreCase = true) ||
                text.contains("slowly falling", ignoreCase = true) ||
                text.contains("ينخفض ببطء") -> GlucoseTrend.FORTY_FIVE_DOWN
            text.contains("rising", ignoreCase = true) || text.contains("يرتفع") -> GlucoseTrend.SINGLE_UP
            text.contains("falling", ignoreCase = true) || text.contains("ينخفض") -> GlucoseTrend.SINGLE_DOWN
            text.contains("steady", ignoreCase = true) ||
                text.contains("stable", ignoreCase = true) ||
                text.contains("مستقر") -> GlucoseTrend.FLAT
            else -> GlucoseTrend.UNKNOWN
        }
    }

    /**
     * Combines a freshly parsed reading with recent history to compute delta & slope-based trend arrow
     * whenever the notification itself didn't include a trend symbol.
     */
    fun buildReadingWithHistory(
        parsed: ParsedPayload,
        timestampMs: Long,
        sourcePackage: String,
        history: List<GlucoseReading>
    ): GlucoseReading {
        // Look for a reference reading 2.5 to 20 minutes prior
        val reference = history
            .filter { timestampMs - it.timestampMs in 150_000L..1_200_000L }
            .minByOrNull { abs((timestampMs - it.timestampMs) - 300_000L) }
            ?: history.lastOrNull { timestampMs - it.timestampMs in 30_000L..1_200_000L }

        val delta = reference?.let { parsed.mgdl - it.mgdl }
        val ratePerMin = reference?.let {
            val minutes = (timestampMs - it.timestampMs) / 60_000.0
            if (minutes >= 0.5) (parsed.mgdl - it.mgdl) / minutes else null
        }

        val resolvedTrend = if (parsed.trend != GlucoseTrend.UNKNOWN) {
            parsed.trend
        } else if (ratePerMin != null) {
            GlucoseTrend.fromRatePerMinute(ratePerMin)
        } else {
            GlucoseTrend.FLAT
        }

        return GlucoseReading(
            mgdl = parsed.mgdl,
            timestampMs = timestampMs,
            trend = resolvedTrend,
            deltaMgdl = delta,
            ratePerMin = ratePerMin,
            sourcePackage = sourcePackage,
            rawText = parsed.normalizedSample
        )
    }

    fun normalizeText(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> sb.append(('0'.code + (ch.code - '٠'.code)).toChar())
                in '۰'..'۹' -> sb.append(('0'.code + (ch.code - '۰'.code)).toChar())
                '٫' -> sb.append('.')
                '\u00A0', '\u2060', '\u200B', '\u200E', '\u200F' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
            .replace("当前血糖:", " ")
            .replace("当前血糖：", " ")
            .trim()
    }

    private fun isArrowChar(ch: Char): Boolean {
        return ch in '\u2190'..'\u21FF' ||
            ch in '\u2790'..'\u27BF' ||
            ch in '\u2B00'..'\u2BFF'
    }
}
