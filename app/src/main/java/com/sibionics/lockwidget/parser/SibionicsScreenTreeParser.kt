package com.sibionics.lockwidget.parser

import com.sibionics.lockwidget.model.GlucoseTrend
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure, unit-testable analyzer for Android AccessibilityNodeInfo trees from SIBIONICS apps
 * (and launcher widgets), engineered to pick ONLY the current live blood glucose hero value
 * while rejecting chart Y-axis labels (40, 70, 180, 250, 350), target ranges (70-180),
 * averages, and Alarm/Profile settings screens.
 */
object SibionicsScreenTreeParser {

    data class ScreenNode(
        val id: Int,
        val parentId: Int,
        val text: String,
        val contentDesc: String = "",
        val viewId: String = "",
        val left: Int = 0,
        val top: Int = 0,
        val right: Int = 0,
        val bottom: Int = 0
    ) {
        val height: Int get() = (bottom - top).coerceAtLeast(0)
        val combinedText: String
            get() = listOf(text.trim(), contentDesc.trim())
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(" ")
    }

    private val EXCLUDED_SCREEN_HEADERS = listOf(
        "alarm settings",
        "alarm target",
        "edit profile",
        "enter sensor code",
        "connect new sensor",
        "register now",
        "forgot password",
        "change password",
        "إعدادات التنبيه",
        "تعديل الملف الشخصي"
    )

    private val EXCLUDED_NODE_CONTEXT_WORDS = listOf(
        "average",
        "avg",
        "target",
        "alarm",
        "alert",
        "gmi",
        "time in range",
        "tir",
        "sensor code",
        "serial",
        "متوسط",
        "الهدف"
    )

    private val RANGE_PATTERN = Regex("""\d+(?:[.,]\d+)?\s*[-~–—]\s*\d+(?:[.,]\d+)?""")
    private val GRAPH_TAB_PATTERN = Regex("""^(?:3|6|12|24)\s*(?:h|hr|hrs|hours|ساعة|ساعات)$""", RegexOption.IGNORE_CASE)
    private val BARE_NUMBER_PATTERN = Regex("""^\d{1,3}(?:[.,]\d{1,2})?$""")

    fun parseScreenNodes(
        rawNodes: List<ScreenNode>,
        packageName: String,
        isLauncherWindow: Boolean = false
    ): SibionicsNotificationParser.ParsedPayload? {
        if (rawNodes.isEmpty()) return null

        val nodes = rawNodes.map {
            it.copy(
                text = SibionicsNotificationParser.normalizeText(it.text),
                contentDesc = SibionicsNotificationParser.normalizeText(it.contentDesc)
            )
        }

        // 1. Reject Settings / Login / Profile / Sensor Pairing screens inside SIBIONICS
        if (!isLauncherWindow) {
            val allLower = nodes.joinToString(" | ") { it.combinedText.lowercase() }
            if (EXCLUDED_SCREEN_HEADERS.any { allLower.contains(it) }) {
                return null
            }
        }

        // 2. If reading a Launcher Home Screen, restrict strictly to SIBIONICS widget subtrees
        val candidatePool = if (isLauncherWindow) {
            filterLauncherSibionicsNodes(nodes)
        } else {
            nodes
        }
        if (candidatePool.isEmpty()) return null

        // 3. Identify Unit Anchor Nodes ("mg/dL", "mmol/L", "ملجم", "مليمول") that are NOT target ranges ("70-180 mg/dL")
        val unitNodes = candidatePool.filter { node ->
            val t = node.combinedText.lowercase()
            val hasUnit = t.contains("mg/dl") || t.contains("mg/d") ||
                t.contains("mmol/l") || t.contains("mmol") ||
                t.contains("ملجم") || t.contains("مليمول")
            hasUnit && !RANGE_PATTERN.containsMatchIn(t) &&
                EXCLUDED_NODE_CONTEXT_WORDS.none { t.contains(it) }
        }

        // 4. Detect Chart Y-Axis columns (3+ bare numbers stacked vertically along same X edge)
        val bareNumericNodes = candidatePool.filter {
            BARE_NUMBER_PATTERN.matches(it.text.trim())
        }
        val yAxisIds = detectVerticalAxisNodeIds(bareNumericNodes)

        val minTop = candidatePool.minOfOrNull { it.top } ?: 0
        val maxBottom = candidatePool.maxOfOrNull { it.bottom } ?: 1000
        val midY = (minTop + maxBottom) / 2

        val explicitMmolScreen = unitNodes.any {
            val t = it.combinedText.lowercase()
            t.contains("mmol") || t.contains("مليمول")
        }

        data class ScoredCandidate(
            val node: ScreenNode,
            val mgdl: Int,
            val score: Int
        )

        val scored = mutableListOf<ScoredCandidate>()

        for (node in candidatePool) {
            if (node.id in yAxisIds) continue
            val raw = node.combinedText.trim()
            if (raw.isEmpty()) continue
            if (RANGE_PATTERN.containsMatchIn(raw)) continue
            if (GRAPH_TAB_PATTERN.matches(raw)) continue

            val lower = raw.lowercase()
            if (EXCLUDED_NODE_CONTEXT_WORDS.any { lower.contains(it) }) continue

            // Also check sibling labels under the same parent (e.g. parent has ["Average", "128", "mg/dL"])
            val siblingTextLower = candidatePool
                .filter { it.parentId != -1 && it.parentId == node.parentId && it.id != node.id }
                .joinToString(" ") { it.combinedText.lowercase() }
            if (EXCLUDED_NODE_CONTEXT_WORDS.any { siblingTextLower.contains(it) }) continue

            // Parse numeric value using our battle-tested parser (passing unit context if paired)
            val sameNodeHasUnit = lower.contains("mg/d") || lower.contains("mmol") ||
                lower.contains("ملجم") || lower.contains("مليمول")
            val sameParentUnit = unitNodes.any { it.parentId != -1 && it.parentId == node.parentId }
            val nearUnitNode = unitNodes.any { isSpatiallyAdjacent(node, it) }

            val viewIdLower = node.viewId.lowercase()
            val hasHeroViewId = (
                viewIdLower.contains("glucose") ||
                    viewIdLower.contains("sugar") ||
                    viewIdLower.contains("tv_bg") ||
                    viewIdLower.contains("bg_value") ||
                    viewIdLower.contains("current_val") ||
                    viewIdLower.contains("reading")
                ) && !viewIdLower.contains("axis") &&
                !viewIdLower.contains("target") &&
                !viewIdLower.contains("avg")

            // Require at least one strong anchor so arbitrary numbers on screen are never guessed
            if (!sameNodeHasUnit && !sameParentUnit && !nearUnitNode && !hasHeroViewId) {
                continue
            }

            val segmentsForParse = if (!sameNodeHasUnit && explicitMmolScreen) {
                listOf(raw, "mmol/L")
            } else if (!sameNodeHasUnit) {
                listOf(raw, "mg/dL")
            } else {
                listOf(raw)
            }

            val parsed = SibionicsNotificationParser.parseSegments(segmentsForParse, packageName) ?: continue

            var score = 0
            if (sameNodeHasUnit) score += 260
            if (sameParentUnit) score += 210
            if (nearUnitNode) score += 160
            if (hasHeroViewId) score += 150
            score += node.height.coerceIn(0, 260)
            if (node.top <= midY) score += 40

            if (score >= 160) {
                scored.add(ScoredCandidate(node, parsed.mgdl, score))
            }
        }

        val winner = scored.maxByOrNull { it.score } ?: return null

        // 5. Look for a trend arrow or phrase on the winning node, its siblings, or spatially adjacent nodes
        val nearbyNodes = candidatePool.filter {
            it.id == winner.node.id ||
                (it.parentId != -1 && it.parentId == winner.node.parentId) ||
                isSpatiallyAdjacent(winner.node, it, maxDx = 320, maxDy = 200)
        }
        var detectedTrend = GlucoseTrend.UNKNOWN
        for (n in nearbyNodes) {
            val t = SibionicsNotificationParser.extractTrend(n.combinedText)
            if (t != GlucoseTrend.UNKNOWN) {
                detectedTrend = t
                break
            }
            val vidTrend = extractTrendFromViewId(n.viewId)
            if (vidTrend != GlucoseTrend.UNKNOWN) {
                detectedTrend = vidTrend
                break
            }
        }

        return SibionicsNotificationParser.ParsedPayload(
            mgdl = winner.mgdl,
            trend = detectedTrend,
            normalizedSample = "Screen(${winner.mgdl} ${detectedTrend.arrow})"
        )
    }

    private fun filterLauncherSibionicsNodes(nodes: List<ScreenNode>): List<ScreenNode> {
        val byId = nodes.associateBy { it.id }
        val childrenByParent = nodes.groupBy { it.parentId }

        // Exclude any subtree belonging to GlucoLock's own widget so we never self-read
        val excludedRoots = nodes.filter { n ->
            n.viewId.startsWith("com.sibionics.lockwidget", ignoreCase = true) ||
                n.combinedText.contains("GlucoLock", ignoreCase = true) ||
                n.combinedText.contains("GLUCOLOCK", ignoreCase = true)
        }.map { node -> if (node.parentId != -1) node.parentId else node.id }.toSet()

        fun isUnderExcluded(node: ScreenNode): Boolean {
            var cur: ScreenNode? = node
            var guard = 0
            while (cur != null && guard++ < 12) {
                if (cur.id in excludedRoots || cur.viewId.startsWith("com.sibionics.lockwidget", true)) {
                    return true
                }
                cur = byId[cur.parentId]
            }
            return false
        }

        val safeNodes = nodes.filterNot { isUnderExcluded(it) }
        if (safeNodes.isEmpty()) return emptyList()

        // Find anchor nodes inside a SIBIONICS / glucose widget on the launcher
        val anchors = safeNodes.filter { n ->
            val t = n.combinedText.lowercase()
            val v = n.viewId.lowercase()
            v.contains("sisensing") || v.contains("sibionics") || v.contains("sijoy") ||
                t.contains("sibionics") || t.contains("mg/dl") || t.contains("mmol/l") ||
                t.contains("ملجم") || t.contains("مليمول")
        }
        if (anchors.isEmpty()) return emptyList()

        // Walk up 2 levels (without hitting the full-screen launcher root) to grab sibling number + unit views
        val safeIds = safeNodes.map { it.id }.toSet()
        val subtreeRoots = anchors.map { anchor ->
            var cur = anchor
            repeat(2) {
                val parent = byId[cur.parentId]
                if (parent != null && parent.parentId != -1 && parent.id in safeIds) {
                    cur = parent
                }
            }
            cur.id
        }.toSet()

        val collected = LinkedHashSet<ScreenNode>()
        fun collectSubtree(rootId: Int, depth: Int) {
            if (depth > 8) return
            byId[rootId]?.takeIf { it.id in safeIds }?.let { collected.add(it) }
            childrenByParent[rootId]?.forEach { child ->
                if (child.id in safeIds) collectSubtree(child.id, depth + 1)
            }
        }
        subtreeRoots.forEach { collectSubtree(it, 0) }
        return collected.toList()
    }

    private fun detectVerticalAxisNodeIds(bareNodes: List<ScreenNode>): Set<Int> {
        if (bareNodes.size < 3) return emptySet()
        val axisIds = mutableSetOf<Int>()
        for (anchor in bareNodes) {
            if (anchor.left == 0 && anchor.right == 0) continue
            val aligned = bareNodes.filter { other ->
                (abs(other.left - anchor.left) <= 28 || abs(other.right - anchor.right) <= 28) &&
                    other.height in 1..85
            }
            val distinctTops = aligned.map { it.top / 20 }.distinct()
            if (aligned.size >= 3 && distinctTops.size >= 3) {
                aligned.forEach { axisIds.add(it.id) }
            }
        }
        return axisIds
    }

    private fun isSpatiallyAdjacent(
        a: ScreenNode,
        b: ScreenNode,
        maxDx: Int = 280,
        maxDy: Int = 160
    ): Boolean {
        if (a.right <= a.left || b.right <= b.left) return false
        val dx = max(0, max(a.left - b.right, b.left - a.right))
        val dy = max(0, max(a.top - b.bottom, b.top - a.bottom))
        return dx <= maxDx && dy <= maxDy
    }

    private fun extractTrendFromViewId(viewId: String): GlucoseTrend {
        if (viewId.isBlank()) return GlucoseTrend.UNKNOWN
        val v = viewId.lowercase()
        return when {
            v.contains("double_up") || v.contains("rapid_up") -> GlucoseTrend.DOUBLE_UP
            v.contains("double_down") || v.contains("rapid_down") -> GlucoseTrend.DOUBLE_DOWN
            v.contains("up_right") || v.contains("slow_up") || v.contains("forty_five_up") -> GlucoseTrend.FORTY_FIVE_UP
            v.contains("down_right") || v.contains("slow_down") || v.contains("forty_five_down") -> GlucoseTrend.FORTY_FIVE_DOWN
            v.contains("arrow_up") || v.contains("trend_up") -> GlucoseTrend.SINGLE_UP
            v.contains("arrow_down") || v.contains("trend_down") -> GlucoseTrend.SINGLE_DOWN
            v.contains("flat") || v.contains("steady") || v.contains("arrow_right") -> GlucoseTrend.FLAT
            else -> GlucoseTrend.UNKNOWN
        }
    }
}
