package com.sibionics.lockwidget.parser

import com.sibionics.lockwidget.model.GlucoseTrend
import com.sibionics.lockwidget.parser.SibionicsScreenTreeParser.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class SibionicsScreenTreeParserTest {

    @Test
    fun extractsHeroReadingFromSibionicsMainScreenAndIgnoresChartAxisAndStats() {
        val nodes = listOf(
            ScreenNode(1, -1, "SIBIONICS GS1", left = 40, top = 60, right = 340, bottom = 110),
            ScreenNode(2, -1, "11 days remaining", left = 680, top = 65, right = 1020, bottom = 105),
            // Hero card container (parentId = 10)
            ScreenNode(11, 10, "134", viewId = "com.sisensing.sijoy:id/tv_glucose_value", left = 350, top = 250, right = 650, bottom = 430),
            ScreenNode(12, 10, "mg/dL", left = 450, top = 435, right = 590, bottom = 480),
            ScreenNode(13, 10, "", contentDesc = "Slowly rising", left = 660, top = 290, right = 740, bottom = 380),
            // Summary & Target range
            ScreenNode(20, 19, "Target 70-180 mg/dL", left = 60, top = 520, right = 450, bottom = 555),
            ScreenNode(22, 21, "Average", left = 520, top = 520, right = 650, bottom = 555),
            ScreenNode(23, 21, "121 mg/dL", left = 660, top = 520, right = 820, bottom = 555),
            // Graph duration tabs
            ScreenNode(30, 29, "3h", left = 100, top = 580, right = 180, bottom = 620),
            ScreenNode(31, 29, "6h", left = 220, top = 580, right = 300, bottom = 620),
            ScreenNode(32, 29, "24h", left = 460, top = 580, right = 560, bottom = 620),
            // Chart Y-axis column stacked vertically at left = 30..85
            ScreenNode(40, 39, "350", left = 30, top = 650, right = 85, bottom = 682),
            ScreenNode(41, 39, "250", left = 30, top = 760, right = 85, bottom = 792),
            ScreenNode(42, 39, "180", left = 30, top = 860, right = 85, bottom = 892),
            ScreenNode(43, 39, "70", left = 34, top = 980, right = 85, bottom = 1012),
            ScreenNode(44, 39, "40", left = 34, top = 1040, right = 85, bottom = 1072)
        )

        val parsed = SibionicsScreenTreeParser.parseScreenNodes(
            rawNodes = nodes,
            packageName = "com.sisensing.sijoy",
            isLauncherWindow = false
        )
        assertNotNull(parsed)
        assertEquals(134, parsed!!.mgdl)
        assertEquals(GlucoseTrend.FORTY_FIVE_UP, parsed.trend)
    }

    @Test
    fun ignoresSibionicsAlarmSettingsScreen() {
        val nodes = listOf(
            ScreenNode(1, -1, "Alarm Settings", left = 40, top = 60, right = 400, bottom = 115),
            ScreenNode(2, 10, "High Glucose Alarm", left = 40, top = 220, right = 500, bottom = 270),
            ScreenNode(3, 10, "180 mg/dL", left = 700, top = 220, right = 960, bottom = 270),
            ScreenNode(4, 11, "Low Glucose Alarm", left = 40, top = 340, right = 500, bottom = 390),
            ScreenNode(5, 11, "70 mg/dL", left = 700, top = 340, right = 960, bottom = 390)
        )

        val parsed = SibionicsScreenTreeParser.parseScreenNodes(
            rawNodes = nodes,
            packageName = "com.sisensing.sijoy",
            isLauncherWindow = false
        )
        assertNull(parsed)
    }

    @Test
    fun readsSibionicsLauncherWidgetWhileIgnoringGlucoLockOwnWidget() {
        val nodes = listOf(
            ScreenNode(1, -1, "12:34", left = 80, top = 100, right = 360, bottom = 220),
            // GlucoLock's own widget on Home Screen (parentId = 50) -> MUST BE IGNORED
            ScreenNode(50, 1, "", left = 40, top = 300, right = 500, bottom = 520),
            ScreenNode(51, 50, "GLUCOLOCK LIVE", viewId = "com.sibionics.lockwidget:id/widget_source_title", left = 60, top = 315, right = 300, bottom = 345),
            ScreenNode(52, 50, "114", viewId = "com.sibionics.lockwidget:id/widget_glucose_value", left = 60, top = 360, right = 220, bottom = 450),
            ScreenNode(53, 50, "mg/dL", viewId = "com.sibionics.lockwidget:id/widget_unit_text", left = 240, top = 410, right = 330, bottom = 445),
            // Official SIBIONICS widget on Home Screen (root = 80, inner row = 82) -> MUST BE READ
            ScreenNode(80, 1, "", left = 540, top = 300, right = 1020, bottom = 520),
            ScreenNode(81, 80, "SIBIONICS", left = 560, top = 315, right = 760, bottom = 345),
            ScreenNode(82, 80, "", left = 560, top = 355, right = 980, bottom = 470),
            ScreenNode(83, 82, "149", left = 565, top = 360, right = 740, bottom = 465),
            ScreenNode(84, 82, "↑", left = 750, top = 375, right = 810, bottom = 455),
            ScreenNode(85, 82, "mg/dL", left = 820, top = 415, right = 930, bottom = 455)
        )

        val parsed = SibionicsScreenTreeParser.parseScreenNodes(
            rawNodes = nodes,
            packageName = "com.sec.android.app.launcher",
            isLauncherWindow = true
        )
        assertNotNull(parsed)
        assertEquals(149, parsed!!.mgdl)
        assertEquals(GlucoseTrend.SINGLE_UP, parsed.trend)
    }

    @Test
    fun parsesMmolMainScreenWithRapidlyRisingPhrase() {
        val nodes = listOf(
            ScreenNode(10, 5, "6.8", viewId = "com.sisensing.sijoy:id/tv_glucose", left = 360, top = 260, right = 620, bottom = 440),
            ScreenNode(11, 5, "mmol/L", left = 440, top = 445, right = 580, bottom = 490),
            ScreenNode(12, 5, "Rapidly rising", left = 380, top = 495, right = 600, bottom = 535)
        )
        val parsed = SibionicsScreenTreeParser.parseScreenNodes(
            rawNodes = nodes,
            packageName = "com.sisensing.sijoy",
            isLauncherWindow = false
        )
        assertNotNull(parsed)
        assertEquals(123, parsed!!.mgdl)
        assertEquals(GlucoseTrend.DOUBLE_UP, parsed.trend)
    }
}
