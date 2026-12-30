package com.unoone.agent.notifications

import android.content.Context

/**
 * Per-app access, ENFORCED at capture (it used to be display-only). The owner's choices live
 * in "Your apps" (preferences "unoone_app_integrations", key "access:<package>" = none | read | rw).
 *
 *  - Until the owner has chosen any app, UnoOne reads every app's notifications: the system
 *    notification-access grant is the consent, and the one-hour promise needs it.
 *  - Once the owner has set at least one app to Read or Read+Write, ONLY those apps are read.
 *    Every other app's notifications are dropped before anything is stored.
 * The intake screen states which of the two is in force ([statusLine]). Pure rules, JVM-tested.
 */
object AppGrantPolicy {
    const val PREFS = "unoone_app_integrations"
    private const val PREFIX = "access:"

    /** package → "read" | "rw" for every app the owner integrated ("none" entries are dropped). */
    fun chosen(all: Map<String, *>): Map<String, String> = all.entries.mapNotNull { (k, v) ->
        val value = (v as? String)?.trim()?.lowercase() ?: return@mapNotNull null
        val pkg = k.removePrefix(PREFIX).trim()
        if (!k.startsWith(PREFIX) || pkg.isEmpty() || (value != "read" && value != "rw")) null else pkg to value
    }.toMap()

    /** WhatsApp and WhatsApp Business are one choice. */
    private val twins = mapOf("com.whatsapp.w4b" to "com.whatsapp", "com.whatsapp" to "com.whatsapp.w4b")
    fun mayCapture(packageName: String, chosen: Map<String, String>): Boolean =
        chosen.isEmpty() || packageName in chosen || twins[packageName]?.let { it in chosen } == true

    fun statusLine(chosen: Map<String, String>): String =
        if (chosen.isEmpty()) "Reading notifications from every app, because no app is set to Read in Your apps. Set at least one app to Read and only those are read."
        else "Reading new notifications only from the ${chosen.size} app${if (chosen.size == 1) "" else "s"} you set to Read in Your apps. " +
            "Other apps are not read from now on; what was captured from them earlier stays until it ages out."

    /** Read at most once every few seconds: the listener asks for every single notification. */
    @Volatile private var cached: Pair<Long, Map<String, String>>? = null
    fun chosen(context: Context): Map<String, String> {
        val now = System.currentTimeMillis()
        cached?.takeIf { now - it.first in 0..3_000 }?.let { return it.second }
        return runCatching { chosen(context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all) }.getOrDefault(emptyMap())
            .also { cached = now to it }
    }
}
