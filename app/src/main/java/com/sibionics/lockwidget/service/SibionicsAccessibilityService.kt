package com.sibionics.lockwidget.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Rect
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.sibionics.lockwidget.data.GlucoseRepository
import com.sibionics.lockwidget.parser.SibionicsNotificationParser
import com.sibionics.lockwidget.parser.SibionicsScreenTreeParser

class SibionicsAccessibilityService : AccessibilityService() {

    private var lastInspectMs: Long = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        GlucoseRepository.appendDebugLog(applicationContext, "Live Screen Reader (Accessibility) connected")
        inspectVisibleWindows(force = true)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == applicationContext.packageName) return

        val now = System.currentTimeMillis()
        if (now - lastInspectMs < 900L) return

        val settings = GlucoseRepository.getSettings(applicationContext)
        val isSibionics = SibionicsNotificationParser.isTargetPackage(pkg, settings)
        val isLauncher = isLikelyLauncherPackage(pkg)
        if (!isSibionics && !isLauncher) return

        lastInspectMs = now
        val root = rootInActiveWindow ?: event.source ?: return
        inspectRootNode(root, pkg, isLauncherWindow = isLauncher)
    }

    override fun onInterrupt() {}

    fun inspectVisibleWindows(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastInspectMs < 900L) return
        lastInspectMs = System.currentTimeMillis()

        val settings = GlucoseRepository.getSettings(applicationContext)
        val winList = runCatching { windows }.getOrNull()
        if (!winList.isNullOrEmpty()) {
            for (win in winList) {
                val root = win.root ?: continue
                val pkg = root.packageName?.toString() ?: continue
                if (pkg == applicationContext.packageName) continue
                val isSibionics = SibionicsNotificationParser.isTargetPackage(pkg, settings)
                val isLauncher = isLikelyLauncherPackage(pkg)
                if (isSibionics || isLauncher) {
                    inspectRootNode(root, pkg, isLauncherWindow = isLauncher)
                }
            }
        } else {
            val root = rootInActiveWindow ?: return
            val pkg = root.packageName?.toString() ?: return
            val isSibionics = SibionicsNotificationParser.isTargetPackage(pkg, settings)
            val isLauncher = isLikelyLauncherPackage(pkg)
            if (isSibionics || isLauncher) {
                inspectRootNode(root, pkg, isLauncherWindow = isLauncher)
            }
        }
    }

    private fun inspectRootNode(
        root: AccessibilityNodeInfo,
        pkg: String,
        isLauncherWindow: Boolean
    ) {
        val nodes = ArrayList<SibionicsScreenTreeParser.ScreenNode>(64)
        var nextId = 1
        fun traverse(node: AccessibilityNodeInfo?, parentId: Int, depth: Int) {
            if (node == null || depth > 18 || nodes.size > 260) return
            val myId = nextId++
            val rect = Rect()
            runCatching { node.getBoundsInScreen(rect) }
            val text = node.text?.toString()?.trim() ?: ""
            val desc = node.contentDescription?.toString()?.trim() ?: ""
            val viewId = node.viewIdResourceName ?: ""

            if (text.isNotEmpty() || desc.isNotEmpty() || viewId.isNotEmpty()) {
                nodes.add(
                    SibionicsScreenTreeParser.ScreenNode(
                        id = myId,
                        parentId = parentId,
                        text = text,
                        contentDesc = desc,
                        viewId = viewId,
                        left = rect.left,
                        top = rect.top,
                        right = rect.right,
                        bottom = rect.bottom
                    )
                )
            }
            val count = node.childCount
            for (i in 0 until count) {
                traverse(runCatching { node.getChild(i) }.getOrNull(), myId, depth + 1)
            }
        }

        traverse(root, -1, 0)
        val parsed = SibionicsScreenTreeParser.parseScreenNodes(
            rawNodes = nodes,
            packageName = pkg,
            isLauncherWindow = isLauncherWindow
        ) ?: return

        val now = System.currentTimeMillis()
        val history = GlucoseRepository.getHistory(applicationContext)
        val reading = SibionicsNotificationParser.buildReadingWithHistory(
            parsed = parsed,
            timestampMs = now,
            sourcePackage = if (isLauncherWindow) "SIBIONICS Home Widget" else "$pkg (Live Screen)",
            history = history
        )
        GlucoseRepository.recordReading(applicationContext, reading)
    }

    private fun isLikelyLauncherPackage(pkg: String): Boolean {
        val p = pkg.lowercase()
        return p.contains("launcher") ||
            p == "com.sec.android.app.launcher" ||
            p == "com.miui.home" ||
            p == "com.oppo.launcher" ||
            p == "com.android.launcher3" ||
            p == "com.google.android.apps.nexuslauncher" ||
            p == "com.huawei.android.launcher" ||
            p == "com.hihonor.android.launcher" ||
            p == "com.transsion.XOSLauncher" ||
            p == "com.transsion.hilauncher"
    }

    companion object {
        @Volatile
        var instance: SibionicsAccessibilityService? = null
            private set

        fun isAccessibilityServiceEnabled(context: Context): Boolean {
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val expected = ComponentName(context, SibionicsAccessibilityService::class.java)
            return enabledServices.split(":").any { entry ->
                ComponentName.unflattenFromString(entry) == expected
            }
        }
    }
}
