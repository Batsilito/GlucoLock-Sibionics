package com.sibionics.lockwidget.parser

import com.sibionics.lockwidget.model.GlucoseReading
import com.sibionics.lockwidget.model.GlucoseTrend
import com.sibionics.lockwidget.model.UserSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SibionicsNotificationParserTest {

    @Test
    fun parsesStandardMgdlNotificationAndIgnoresClockTime() {
        val segments = listOf("SIBIONICS GS1", "118 mg/dL →", "Updated at 12:45")
        val parsed = SibionicsNotificationParser.parseSegments(segments, "com.sisensing.sijoy")
        assertNotNull(parsed)
        assertEquals(118, parsed!!.mgdl)
        assertEquals(GlucoseTrend.FLAT, parsed.trend)
    }

    @Test
    fun parsesMultiTextViewRemoteViewsSegments() {
        val segments = listOf("SIBIONICS", "154", "mg/dL", "↗", "11 days", "09:15 PM")
        val parsed = SibionicsNotificationParser.parseSegments(segments, "com.sisensing.gs3")
        assertNotNull(parsed)
        assertEquals(154, parsed!!.mgdl)
        assertEquals(GlucoseTrend.FORTY_FIVE_UP, parsed.trend)
    }

    @Test
    fun parsesMmolWithDotAndCommaDecimals() {
        val dotParsed = SibionicsNotificationParser.parseSegments(
            listOf("6.5 mmol/L", "Steady"),
            "com.sisensing.sijoy"
        )
        assertNotNull(dotParsed)
        assertEquals(117, dotParsed!!.mgdl)
        assertEquals(GlucoseTrend.FLAT, dotParsed.trend)

        val commaParsed = SibionicsNotificationParser.parseSegments(
            listOf("SIBIONICS", "8,2", "mmol/L", "↓"),
            "com.sisensing.sijoy"
        )
        assertNotNull(commaParsed)
        assertEquals(148, commaParsed!!.mgdl)
        assertEquals(GlucoseTrend.SINGLE_DOWN, commaParsed.trend)
    }

    @Test
    fun parsesArabicIndicDigitsAndUnits() {
        val segments = listOf("١٢٦ ملجم/ديسيلتر →", "قبل ٥ دقائق")
        val parsed = SibionicsNotificationParser.parseSegments(segments, "com.sisensing.sijoy")
        assertNotNull(parsed)
        assertEquals(126, parsed!!.mgdl)
        assertEquals(GlucoseTrend.FLAT, parsed.trend)
    }

    @Test
    fun parsesLoAndHiSensorBounds() {
        val lo = SibionicsNotificationParser.parseSegments(listOf("LO", "mg/dL", "↓↓"), "com.sisensing.sijoy")
        assertNotNull(lo)
        assertEquals(39, lo!!.mgdl)
        assertEquals(GlucoseTrend.DOUBLE_DOWN, lo.trend)

        val hi = SibionicsNotificationParser.parseSegments(listOf("HI mg/dL ↑↑"), "com.sisensing.sijoy")
        assertNotNull(hi)
        assertEquals(401, hi!!.mgdl)
        assertEquals(GlucoseTrend.DOUBLE_UP, hi.trend)
    }

    @Test
    fun derivesSlopeTrendAndDeltaFromHistoryWhenArrowAbsent() {
        val t0 = 1_700_000_000_000L
        val prior = GlucoseReading(
            mgdl = 110,
            timestampMs = t0,
            trend = GlucoseTrend.FLAT
        )
        val parsed = SibionicsNotificationParser.parseSegments(
            listOf("122 mg/dL"),
            "com.sisensing.sijoy"
        )!!
        assertEquals(GlucoseTrend.UNKNOWN, parsed.trend)

        // +12 mg/dL over 5 minutes = +2.4 mg/dL/min => SINGLE_UP
        val enriched = SibionicsNotificationParser.buildReadingWithHistory(
            parsed = parsed,
            timestampMs = t0 + 5 * 60_000L,
            sourcePackage = "com.sisensing.sijoy",
            history = listOf(prior)
        )
        assertEquals(12, enriched.deltaMgdl)
        assertEquals(GlucoseTrend.SINGLE_UP, enriched.trend)
    }

    @Test
    fun rejectsNonGlucoseConnectionStatusNotification() {
        val parsed = SibionicsNotificationParser.parseSegments(
            listOf("SIBIONICS GS1", "Sensor connected • 14 days remaining", "Battery 92%"),
            "com.sisensing.sijoy"
        )
        assertNull(parsed)
    }

    @Test
    fun matchesKnownAndRegionalSisensingPackages() {
        val settings = UserSettings()
        assertTrue(SibionicsNotificationParser.isTargetPackage("com.sisensing.sijoy", settings))
        assertTrue(SibionicsNotificationParser.isTargetPackage("com.sisensing.gs3", settings))
        assertTrue(SibionicsNotificationParser.isTargetPackage("com.sisensing.regional.mena", settings))
        assertFalse(SibionicsNotificationParser.isTargetPackage("com.whatsapp", settings))
    }
}
