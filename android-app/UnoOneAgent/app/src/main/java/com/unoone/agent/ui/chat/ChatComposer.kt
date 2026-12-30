package com.unoone.agent.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * One menu item in the composer "+" capability menu. Presentation only — every item routes to
 * an existing, safety-gated lane; nothing here opens a new side-effect path.
 */
data class CapabilityItem(
    val label: String,
    val description: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/** The composer: capability hub ("+" menu) + mic + text + send, one row, like the chat panel. */
@Composable
fun ChatComposer(
    text: String,
    onTextChange: (String) -> Unit,
    onSend: () -> Unit,
    onMic: () -> Unit,
    listening: Boolean,
    isProcessing: Boolean,
    capabilities: List<CapabilityItem>,
    modifier: Modifier = Modifier,
    canSubmitText: Boolean = !isProcessing,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = androidx.compose.ui.Alignment.Bottom,
        ) {
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    enabled = !isProcessing,
                    modifier = Modifier.semantics { contentDescription = "Open capabilities menu" },
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    capabilities.forEach { item ->
                        DropdownMenuItem(
                            text = { Text(item.label) },
                            enabled = item.enabled && !isProcessing,
                            onClick = { menuOpen = false; item.onClick() },
                            modifier = Modifier.semantics { contentDescription = item.description },
                        )
                    }
                }
            }
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Message input. Ask anything or give the agent a command." },
                placeholder = { Text(if (isProcessing && canSubmitText) "Queue a message" else "Ask anything, or give a command") },
                maxLines = 4,
            )
            IconButton(
                onClick = onMic,
                enabled = !isProcessing,
                modifier = Modifier.semantics {
                    contentDescription = if (listening) "Stop listening" else "Speak instead of typing"
                },
            ) {
                Icon(if (listening) Icons.Filled.Stop else Icons.Filled.Mic, contentDescription = null)
            }
            IconButton(
                onClick = onSend,
                enabled = canSubmitText && text.isNotBlank(),
                modifier = Modifier.semantics { contentDescription = "Send message" },
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = null,
                    tint = if (text.isNotBlank() && canSubmitText) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}