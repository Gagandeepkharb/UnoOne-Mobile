package com.unoone.agent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.unoone.agent.notifications.NotificationUrgencyPolicy
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.notifications.NotificationIntake
import com.unoone.agent.storage.dao.NotificationEventDao
import java.text.DateFormat
import java.util.Date

/**
 * Read-only notification intake (user-granted listener access). Shows the REAL system grant
 * state and the bounded captured events; nothing here can reply, dismiss, or act — intake only
 * feeds what the assistant KNOWS, always as data. Retained rows are bounded (newest 200).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationIntakeScreen(
    onBack: () -> Unit,
    dao: NotificationEventDao,
    /** Round 1 (2026-11-16): the sweep's honest status line (incl. the nothing-line) shows HERE, in-app. */
    runtimeDao: com.unoone.agent.storage.dao.AssistantRuntimeDao? = null,
) {
    var sweepStatus by remember { mutableStateOf("") }
    var resumeTick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(runtimeDao, resumeTick) {
        sweepStatus = com.unoone.agent.assistant.SweepStatusLine.render(
            runCatching { runtimeDao?.get() }.getOrNull()?.let { it.lastSweepAt to it.lastNote })
    }
    var events by remember { mutableStateOf<List<com.unoone.agent.storage.entity.NotificationEventEntity>>(emptyList()) }
    val context = LocalContext.current
    var granted by remember { mutableStateOf(NotificationIntake.isGranted(context)) }
    var enabled by remember { mutableStateOf(AgentRuntimeGate.isEnabled()) }
    LaunchedEffect(Unit) { dao.observeRecent(100).collect { events = it } }
    // The user grants in SYSTEM settings; returning to this screen must re-check, or the
    // banner keeps claiming access is missing after it was granted (and vice versa).
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                granted = NotificationIntake.isGranted(context)
                enabled = AgentRuntimeGate.isEnabled()
                resumeTick++ // re-read the sweep status so the line is never stale after a return
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Notification intake") }, navigationIcon = {
            IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Back to chat" }) {
                Text("←")
            }
        })
        Row(Modifier.padding(12.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    !enabled -> "Capture paused: UnoOne is disabled. Rows below are retained history, not live access."
                    granted -> "Access granted. Read-only captured excerpts; source/time and unverified keyword hints are shown below. " +
                        com.unoone.agent.notifications.AppGrantPolicy.statusLine(com.unoone.agent.notifications.AppGrantPolicy.chosen(context))
                    else -> "Notification access is off. Rows below are retained history only; grant access explicitly to capture new arrivals."
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).semantics {
                    contentDescription = if (!enabled) "Notification capture is paused; retained history only"
                        else if (granted) "Notification access is on; read-only captured excerpts"
                        else "Notification access is off; retained history only; grant in system settings"
                },
            )
            if (!granted) {
                TextButton(
                    onClick = {
                        NotificationIntake.openGrantSettings(context)
                        granted = NotificationIntake.isGranted(context)
                    },
                    modifier = Modifier.semantics { contentDescription = "Open notification access settings" },
                ) { Text("Grant") }
            }
        }
        if (sweepStatus.isNotBlank()) {
            Text(sweepStatus, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        }
        HorizontalDivider()
        if (events.isEmpty()) {
            Box(Modifier.padding(24.dp)) {
                Text(
                    "No notifications captured yet. Captured events are bounded (the newest 200 are kept) " +
                        "and are used only as read-only context.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize()) {
                items(events, key = { it.id }) { event ->
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth()) {
                        Text(
                            "${event.packageName} · " +
                                DateFormat.getDateTimeInstance().format(Date(event.postedAt)),
                            style = MaterialTheme.typography.labelSmall,
                        )
                        val hint = NotificationUrgencyPolicy.classify(event.title, event.text)
                        Text("${hint.label} · ${hint.reason}", style = MaterialTheme.typography.labelSmall)
                        Text(event.title, style = MaterialTheme.typography.titleSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (event.text.isNotBlank()) {
                            Text(event.text, style = MaterialTheme.typography.bodySmall,
                                maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}