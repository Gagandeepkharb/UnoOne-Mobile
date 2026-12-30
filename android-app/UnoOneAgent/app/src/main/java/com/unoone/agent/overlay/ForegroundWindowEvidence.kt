package com.unoone.agent.overlay

import android.os.Looper
import com.unoone.agent.core.runtime.GlobalTaskCancellation

/** Frozen pre-chat source identity; never screen text. RouteApp must still bind fresh native evidence. */
object ForegroundWindowEvidence {
    @Volatile var current: ForegroundEvidenceReceipt? = null
        internal set

    /** Public native window/root metadata; includes every window, never a package-filtered graph. */
    private fun describeWindow(w: android.view.accessibility.AccessibilityWindowInfo,
                               metrics: android.util.DisplayMetrics): UnderlayScope.Window {
        val bounds = android.graphics.Rect(); w.getBoundsInScreen(bounds)
        val root = w.root
        return try {
            UnderlayScope.Window(w.id,
                w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION, w.layer,
                system = w.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM,
                rootPackage = root?.packageName?.toString(), rootWindowId = root?.windowId,
                active = w.isActive, focused = w.isFocused, title = w.title?.toString(),
                bounds = UnderlayScope.Bounds(bounds.left, bounds.top, bounds.right, bounds.bottom),
                screenWidth = metrics.widthPixels, screenHeight = metrics.heightPixels)
        } finally { @Suppress("DEPRECATION") root?.recycle() }
    }

    fun capture(): ForegroundEvidenceReceipt? {
        val service = com.unoone.agent.accessibilitycontrol.UnoOneAccessibilityService.getInstance() ?: return null
        return runCatching {
            ForegroundEvidenceReceipt.capture(object : ForegroundEvidenceReceipt.Source {
                override fun generation() = GlobalTaskCancellation.generation
                override fun sequence() = service.eventSequence
                override fun now() = android.os.SystemClock.elapsedRealtime()
                override fun activeRoot(): ForegroundEvidenceReceipt.Identity? {
                    val root = service.rootInActiveWindow ?: return null
                    return try { root.packageName?.toString()?.let { ForegroundEvidenceReceipt.Identity(it, root.windowId) } }
                    finally { @Suppress("DEPRECATION") root.recycle() }
                }
                override fun activeApplication(): ForegroundEvidenceReceipt.Identity? {
                    val windows = service.windows
                    return try {
                        // Metadata-only structural bars do not discard any foreign app/overlay from the graph.
                        val appId = UnderlayScope.soleUnobscuredApplication(windows.map {
                            describeWindow(it, service.resources.displayMetrics)
                        }) ?: return null
                        val window = windows.singleOrNull { it.id == appId } ?: return null
                        if (!window.isActive || window.id < 0) return null
                        val root = window.root ?: return null
                        try {
                            if (root.windowId != window.id) null else root.packageName?.toString()?.let {
                                ForegroundEvidenceReceipt.Identity(it, root.windowId)
                            }
                        } finally { @Suppress("DEPRECATION") root.recycle() }
                    } finally { windows.forEach { @Suppress("DEPRECATION") it.recycle() } }
                }
            })
        }.getOrNull()
    }
}
