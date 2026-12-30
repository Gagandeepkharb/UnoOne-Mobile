package com.unoone.agent.phonecontrol

import android.content.Context
import android.content.Intent
import java.util.Locale

/** Visible launchable apps only. An empty result means unavailable/hidden, never permission to guess. */
class AppRegistry(context: Context, private val aliases: Map<String, Set<String>> = emptyMap()) {
    private val pm = context.applicationContext.packageManager
    data class App(val packageName: String, val label: String, val versionCode: Long)
    sealed class Resolution {
        data class Found(val app: App) : Resolution()
        data class Ambiguous(val packages: Set<String>) : Resolution()
        data object Unavailable : Resolution()
    }
    @Suppress("DEPRECATION")
    fun discover(): List<App> = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        .mapNotNull { result ->
            val info = result.activityInfo ?: return@mapNotNull null
            if (!info.enabled || !info.applicationInfo.enabled || !info.exported) return@mapNotNull null
            runCatching { App(info.packageName, result.loadLabel(pm).toString(), pm.getPackageInfo(info.packageName, 0).longVersionCode) }.getOrNull()
        }.distinctBy { it.packageName }.sortedBy { it.packageName }

    /**
     * 2026-12-20 owner say-same cure (device-proven): the launcher's per-ACTIVITY label and the
     * APPLICATION's label are two different names the same app answers to — WhatsApp Business's
     * main activity labels itself "WA Business" (labelRes 0x7f126edd) while its application label
     * is "WhatsApp Business", and owners say the latter. Match candidates carry both, so any app
     * resolves from either name. Universal: no keyword lists, no model or brand branches.
     */
    private val applicationLabels: List<App> by lazy {
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .mapNotNull { result ->
                val info = result.activityInfo ?: return@mapNotNull null
                if (!info.enabled || !info.applicationInfo.enabled || !info.exported) return@mapNotNull null
                runCatching {
                    App(info.packageName, info.applicationInfo.loadLabel(pm).toString(),
                        pm.getPackageInfo(info.packageName, 0).longVersionCode)
                }.getOrNull()
            }.distinctBy { it.packageName }
    }

    /** Every name row an app answers to: its activity label and its application label. */
    private fun nameRows(): List<Pair<App, App>> = discover().map { a ->
        a to (applicationLabels.firstOrNull { it.packageName == a.packageName } ?: a)
    }
    /** Resolves at use-time, so install/removal and label changes cannot leave a stale authority cache.
     *  2026-12-19 owner say-same mandate: exact misses fall through to the SAME tested phonetic
     *  chain as voice (SpokenCommand.find) — "whats up" resolves to WhatsApp on any phone, while
     *  two identical loose shapes fail closed instead of guessing. Aliases keep precedence order. */
    fun resolve(name: String): Resolution {
        val key = name.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return Resolution.Unavailable
        val rows = nameRows()
        val visible = rows.map { it.first }
        val aliasPackages = aliases.entries.filter { it.key.lowercase(Locale.ROOT) == key }.flatMap { it.value }.toSet()
        val matches = rows.filter { row ->
                row.first.packageName.lowercase(Locale.ROOT) == key ||
                    row.first.label.lowercase(Locale.ROOT) == key ||
                    row.second.label.lowercase(Locale.ROOT) == key ||
                    row.first.packageName in aliasPackages
            }.map { it.first }.distinctBy { it.packageName }
        if (matches.isNotEmpty()) return when (matches.size) {
            1 -> Resolution.Found(matches.single())
            else -> Resolution.Ambiguous(matches.map { it.packageName }.toSet())
        }
        if (aliasPackages.isNotEmpty()) return Resolution.Unavailable
        // Say-same runs over BOTH name rows: the launcher activity's label and the application's
        // label; the union of candidate packages closes on one package when both name sets agree.
        val spoke = visible.map { com.unoone.agent.core.voice.SpokenCommand.App(it.packageName, it.label) }
        val spokenAlt = rows.map { com.unoone.agent.core.voice.SpokenCommand.App(it.second.packageName, it.second.label) }
        val candidates = linkedSetOf<String>()
        for (table in listOf(spoke, spokenAlt)) {
            when (val saySame = com.unoone.agent.core.voice.SpokenCommand.find(name, table)) {
                is com.unoone.agent.core.voice.SpokenCommand.Found.One -> candidates.add(saySame.app.packageName)
                is com.unoone.agent.core.voice.SpokenCommand.Found.Several -> saySame.apps.forEach { candidates.add(it.packageName) }
                else -> {}
            }
        }
        if (candidates.size == 1) {
            val app = visible.single { it.packageName == candidates.single() }
            return Resolution.Found(app)
        }
        if (candidates.size > 1) return Resolution.Ambiguous(candidates.toSet())
        // Final escalation tiers (2026-12-20 owner: "even if accent fails, pick the closest"):
        // containment on exact label/package text, then loose-prefix in either direction over the
        // app's collapsed key — checked against BOTH name rows of every app. Fails closed when two
        // or more apps tie so it never silently picks the wrong one.
        val spokenKey = key.takeIf { it.length >= 4 } ?: return Resolution.Unavailable
        val spokenLoose = com.unoone.agent.core.voice.SpokenCommand.looseKey(spokenKey)
        val byClosest = rows.filter { row ->
            fun tier(label: String): Boolean {
                val labelKey = label.lowercase(Locale.ROOT)
                val labelLoose = com.unoone.agent.core.voice.SpokenCommand.looseKey(labelKey)
                return labelKey.contains(spokenKey) || pkgKeyOf(row.first).contains(spokenKey) ||
                    (labelLoose.startsWith(spokenLoose) || spokenLoose.startsWith(labelLoose))
            }
            tier(row.first.label) || tier(row.second.label)
        }.distinctBy { it.first.packageName }
        return when (byClosest.size) {
            1 -> Resolution.Found(byClosest.single().first)
            else -> Resolution.Ambiguous(byClosest.map { it.first.packageName }.toSet())
        }
    }
    private fun pkgKeyOf(app: App): String = app.packageName.lowercase(Locale.ROOT)
    /** Compatibility is opt-in and still checked against current visibility; legacy resolver is unchanged. */
    fun resolveLegacyName(name: String): Resolution {
        val direct = resolve(name)
        if (direct !is Resolution.Unavailable) return direct
        return PackageResolver.resolveAppName(name)?.let { resolve(it) } ?: Resolution.Unavailable
    }
    fun launchIntent(name: String): Intent? = (resolve(name) as? Resolution.Found)?.let {
        pm.getLaunchIntentForPackage(it.app.packageName)?.setPackage(it.app.packageName)
    }
}
