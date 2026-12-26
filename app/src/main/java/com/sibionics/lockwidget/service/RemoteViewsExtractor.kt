package com.sibionics.lockwidget.service

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import com.sibionics.lockwidget.R

/**
 * Extracts text strings from Android RemoteViews (used by both custom Notifications and hosted AppWidgets)
 * using two complementary layers:
 *  1. Themed FrameLayout inflation + full view tree traversal (including non-visible & contentDescription nodes)
 *  2. Reflection over RemoteViews internal mActions list so strings are recovered even if foreign package XML fails to inflate.
 */
object RemoteViewsExtractor {

    fun extractAllStrings(context: Context, remoteViews: RemoteViews?): List<String> {
        if (remoteViews == null) return emptyList()
        val collected = LinkedHashSet<String>()

        // Layer 1: Inflate into a themed non-null FrameLayout parent
        runCatching {
            val themedCtx = ContextThemeWrapper(context, R.style.Theme_SibionicsLockWidget)
            val parent = FrameLayout(themedCtx)
            val inflated = remoteViews.apply(themedCtx, parent)
            collectFromViewHierarchy(inflated, collected)
        }

        // Layer 2: Reflect internal mActions (ReflectionAction / BaseReflectionAction CharSequence values)
        runCatching {
            extractViaActionsReflection(remoteViews, collected)
        }

        return collected.toList()
    }

    fun collectFromViewHierarchy(view: View?, sink: MutableSet<String>) {
        if (view == null) return
        if (view is TextView) {
            val text = view.text?.toString()?.trim()
            if (!text.isNullOrEmpty()) sink.add(text)
        }
        val desc = view.contentDescription?.toString()?.trim()
        if (!desc.isNullOrEmpty()) sink.add(desc)

        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectFromViewHierarchy(view.getChildAt(i), sink)
            }
        }
    }

    private fun extractViaActionsReflection(remoteViews: RemoteViews, sink: MutableSet<String>) {
        var cls: Class<*>? = remoteViews.javaClass
        var actionsField: java.lang.reflect.Field? = null
        while (cls != null && actionsField == null) {
            actionsField = runCatching { cls!!.getDeclaredField("mActions") }.getOrNull()
            cls = cls.superclass
        }
        actionsField?.isAccessible = true
        val actions = actionsField?.get(remoteViews) as? Iterable<*> ?: return

        for (action in actions) {
            if (action == null) continue
            var aCls: Class<*>? = action.javaClass
            while (aCls != null && aCls != Any::class.java) {
                for (field in aCls.declaredFields) {
                    runCatching {
                        field.isAccessible = true
                        when (val v = field.get(action)) {
                            is CharSequence -> {
                                val s = v.toString().trim()
                                // Ignore internal method names like "setText" or "setImageResource"
                                if (s.isNotEmpty() && !s.startsWith("set") && s != "getText") {
                                    sink.add(s)
                                }
                            }
                            is RemoteViews -> extractViaActionsReflection(v, sink)
                        }
                    }
                }
                aCls = aCls.superclass
            }
        }
    }
}
