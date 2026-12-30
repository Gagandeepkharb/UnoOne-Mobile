package com.unoone.agent.ui.screens

import androidx.core.content.edit
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 2026-11-14 owner directive: no API/OAuth hassle for apps that are already
 * installed on this phone. This manager AUTO-DETECTS every launchable app via
 * PackageManager; the owner picks access per app:
 *   Not integrated | Read | Read+Write.
 * Sign-in always stays inside the REAL app (UnoOne never holds a password):
 * read = that app's notifications flow into UnoOne's local intake (user-granted
 * listener); write = UnoOne opens the app and acts step by step with the owner's
 * approval. Bank and payment apps are pinned to READ-ONLY by policy — the write
 * chip is disabled and labeled, so money apps can only be watched, never driven.
 * Persistence: SharedPreferences "unoone_app_integrations" (per-app access).
 */
data class UnoAppEntry(val label: String, val pkg: String, val financial: Boolean)

// Finance detection lives in [com.unoone.agent.safety.FinanceApps] (same hint list) so the
// notification capture lane applies the identical pin.
private fun isFinancialApp(pkg: String, label: String): Boolean =
    com.unoone.agent.safety.FinanceApps.isFinancial(pkg, label)

private fun detectApps(context: Context): List<UnoAppEntry> {
    val pm = context.packageManager
    val self = context.packageName
    // Only apps the phone can actually open appear here — the launch row opens the app exactly like the
    // side panel does. Asked for as "apps with a launcher icon", which the manifest's <queries> entry
    // declares, rather than as "every installed package".
    val launcher = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(launcher, 0)
        .mapNotNull { it.activityInfo?.applicationInfo }
        .distinctBy { it.packageName }
        .mapNotNull { info ->
            if (info.packageName == self) return@mapNotNull null
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(info.packageName)
            UnoAppEntry(label, info.packageName, isFinancialApp(info.packageName, label))
        }
        .sortedBy { it.label.lowercase() }
}

private fun accessOf(prefs: SharedPreferences, pkg: String): String =
    prefs.getString("access:$pkg", null) ?: "none"

@Composable
fun AppManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("unoone_app_integrations", Context.MODE_PRIVATE) }
    // Selection lives in observable state so a tap re-renders its chip the same frame —
    // the SharedPreferences read alone does not trigger recomposition.
    val access = remember { mutableStateMapOf<String, String>() }
    var apps by remember { mutableStateOf(emptyList<UnoAppEntry>()) }
    var loaded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) } // bump to re-render after a write

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.Default) { detectApps(context) }
        for (a in apps) access[a.pkg] = accessOf(prefs, a.pkg)
        loaded = true
    }

    val integratedCount = access.values.count { it != "none" }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // ---- Header ------------------------------------------------------
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack) { Text("Back") }
            Spacer(Modifier.width(8.dp))
            Column {
                Text("Your apps", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    if (loaded) "Detected on this phone · $integratedCount integrated" else "Detecting…",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "No passwords, no accounts here. Sign-in happens inside each real app. " +
                "Read = UnoOne watches that app's notifications locally. Read+Write = UnoOne may " +
                "draft inside the app for you — but every message, mail or post is shown to you " +
                "first as a review draft and is sent only after you approve it.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search apps") }
        )
        Spacer(Modifier.height(8.dp))
        if (!loaded) LinearProgressIndicator(Modifier.fillMaxWidth())

        val shown = apps.filter {
            query.isBlank() || it.label.contains(query, ignoreCase = true) || it.pkg.contains(query, ignoreCase = true)
        }
        LazyColumn(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(shown, key = { it.pkg }) { app ->
                AppAccessRow(
                    app = app,
                    current = access[app.pkg] ?: "none",
                    onSet = { value ->
                        access[app.pkg] = value
                        prefs.edit { if (value == "none") remove("access:${app.pkg}") else putString("access:${app.pkg}", value) }
                        tick++
                    }
                )
            }
        }
    }
}

@Composable
private fun AppAccessRow(app: UnoAppEntry, current: String, onSet: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(app.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (app.financial) {
                        Spacer(Modifier.width(6.dp))
                        AssistChip(onClick = {}, label = { Text("Money app · read only", style = MaterialTheme.typography.labelSmall) })
                    }
                }
                Text(app.pkg, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(
                selected = current == "none",
                onClick = { onSet("none") },
                label = { Text("Off") }
            )
            FilterChip(
                selected = current == "read",
                onClick = { onSet("read") },
                label = { Text("Read") }
            )
            if (app.financial) {
                // Policy: financial apps are view-only. Show the limit, not a dead button.
                Text(
                    "Write disabled for money apps",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )
            } else {
                FilterChip(
                    selected = current == "rw",
                    onClick = { onSet("rw") },
                    label = { Text("Read+Write") }
                )
            }
        }
    }
}
