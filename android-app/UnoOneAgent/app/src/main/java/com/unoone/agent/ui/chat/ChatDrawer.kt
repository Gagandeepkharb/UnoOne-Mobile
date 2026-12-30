package com.unoone.agent.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.unoone.agent.storage.entity.ConversationThreadEntity

/**
 * 2026-11-14 owner reorganization: this drawer holds ONLY conversations (new chat + threads +
 * archive). Every other function moved to the MAIN left panel on the home screen — including
 * phone ↔ computer pairing, which the owner explicitly placed there — so nothing exists in
 * two places.
 */
@Composable
fun ChatDrawer(
    threads: List<ConversationThreadEntity>,
    activeThreadId: String?,
    onNewChat: () -> Unit,
    onSelectThread: (String) -> Unit,
    onArchiveThread: (String) -> Unit,
) {
    androidx.compose.material3.ModalDrawerSheet {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
        ) {
            TextButton(onClick = onNewChat, modifier = Modifier.semantics { contentDescription = "Start a new chat thread" }) {
                Text("New chat")
            }
            HorizontalDivider()
            Spacer(Modifier.height(8.dp))
            Text("Conversations", style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 8.dp))
            // 2026-12-22 panel audit (owner): searchable, day-grouped history — Today /
            // Yesterday / Previous 7 days / Older — so the owner finds a conversation by when
            // they had it, not by recall.
            var query by remember { mutableStateOf("") }
            androidx.compose.material3.OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text("Search conversations") },
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            )
            val zone: java.time.ZoneId = java.time.ZoneId.systemDefault()
            val today: java.time.LocalDate = java.time.LocalDate.now(zone)
            var previous: String? = null // per-composition cursor (final review P2-7)
            val shown = threads.filter {
                query.isBlank() || it.title.contains(query, ignoreCase = true)
            }
            shown.forEach { thread ->
                val day = java.time.Instant.ofEpochMilli(thread.lastActiveAt).atZone(zone).toLocalDate()
                val label = when {
                    day == today -> "Today"
                    day == today.minusDays(1) -> "Yesterday"
                    day > today.minusDays(8) -> "Previous 7 days"
                    else -> "Older"
                }
                if (label != previous) {
                    previous = label
                    Text(label, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp))
                }
                val selected = thread.id == activeThreadId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !selected) { onSelectThread(thread.id) }
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                        .semantics {
                            contentDescription = if (selected) "Current conversation: ${thread.title}"
                            else "Open conversation: ${thread.title}"
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = thread.title.ifBlank { "Conversation" },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    IconButton(
                        onClick = { onArchiveThread(thread.id) },
                        modifier = Modifier.semantics {
                            contentDescription = "Hide conversation \"${thread.title}\" from the drawer. Its turns stay saved."
                        },
                    ) {
                        Icon(
                            Icons.Filled.Archive,
                            contentDescription = null,
                        )
                    }
                }
            }
            if (shown.isEmpty() && query.isNotBlank()) {
                Text("No conversation matches that search.", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(8.dp))
            }
        }
    }
}
