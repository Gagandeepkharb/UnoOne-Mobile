package com.unoone.agent.phonecontrol

import android.content.Context

/** Finds the installed, launchable app a spoken or typed name means. Looks at the phone each time, so it is never stale. */
class AppFinder(context: Context) {
    private val context = context.applicationContext
    data class Hit(val packageName: String, val label: String)

    /** Only the exact name under an icon, for steps that act inside an app; two apps with that same name are told apart by use. */
    fun findExact(name: String): Hit? {
        val installed = AppRegistry(context).discover().filter { it.label.equals(name.trim(), ignoreCase = true) }
        return installed.maxByOrNull { app -> runCatching { context.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime }.getOrDefault(0L) }
            ?.let { Hit(it.packageName, it.label) }
    }

    fun find(name: String): Hit? {
        // 2026-12-20: resolve through the registry's full chain — exact, say-same, then the
        // containment/prefix tiers — over BOTH names an app answers to (its launcher activity
        // label and its application label; device-proven: WhatsApp Business's activity labels
        // itself "WA Business" while its application label is "WhatsApp Business").
        // 2026-12-22 (harness audit B5): Ambiguous is a FAIL-CLOSED miss, not a winner-pick —
        // two "Calendar"s never auto-launch the newest; the executor asks for the full name.
        val registry = AppRegistry(context)
        return when (val resolution = registry.resolve(name)) {
            is AppRegistry.Resolution.Found -> Hit(resolution.app.packageName, resolution.app.label)
            is AppRegistry.Resolution.Ambiguous, AppRegistry.Resolution.Unavailable -> null
        }
    }
}
