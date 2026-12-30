package com.unoone.agent.ui.screens

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.phonecontrol.ChromeLookup
import com.unoone.agent.privacy.OfflineOnly

/** Android Custom Tabs intent protocol. Null session requests a tab without warming the browser,
 * preloading a query, granting DOM access or sharing the local secure WebView. */
internal object PublicTab {
    const val SESSION = "android.support.customtabs.extra.SESSION"
    fun request(query: String): Intent? = ChromeLookup.url(query)?.let { target ->
        Intent(Intent.ACTION_VIEW, target.toUri()).apply {
            setPackage(ChromeLookup.PACKAGE)
            putExtras(Bundle().apply { putBinder(SESSION, null) })
            putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1)
            putExtra("android.support.customtabs.extra.SHARE_MENU_ITEM", false)
        }
    }
    fun open(context: Context, query: String): String {
        if (!AgentRuntimeGate.isEnabled()) return "Enable UnoOne before browsing."
        if (OfflineOnly.isOn(context)) return "Offline only is on. No tab was requested."
        val intent = request(query) ?: return "Use a single line of search terms."
        return try {
            context.startActivity(intent)
            "Chrome tab requested. Chrome may open a full window instead. Results were not read."
        } catch (_: Exception) { "Chrome could not open. Check that it is installed and enabled." }
    }
}
