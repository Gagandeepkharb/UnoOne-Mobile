package com.unoone.agent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.unoone.agent.UnoOneApplication
import kotlinx.coroutines.launch

/**
 * 2026-12-22 panel audit / owner directive: "Memory (view/edit/wipe local facts)". The owner can
 * finally SEE what UnoOne remembers — the memory audit named "no owner-visible inventory" the
 * single biggest trust gap. Rows shown are the sentences the owner taught ("remember that …"),
 * newest first. Every edit/forget runs through the ONE vault-mirrored LivingMemoryService lane
 * (the same `forget that …` path the voice lane uses), so vault receipts and the answer lanes
 * stay exactly consistent — the screen is another front door, never a second write path.
 */
@Composable
fun MemoryScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val application = context.applicationContext as? UnoOneApplication
    val facts = remember { androidx.compose.runtime.mutableStateOf<List<String>>(emptyList()) }
    val loaded = remember { mutableStateOf(false) }
    // Final review P2-6: the forget lane's reply is never eaten silently — a hit-multiple
    // ("Say forget that followed by the exact sentence") or unparseable case is shown verbatim.
    val laneReply = remember { androidx.compose.runtime.mutableStateOf<String?>(null) }

    suspend fun reload() {
        try {
            facts.value = application?.livingMemoryService?.facts().orEmpty()
                .map { it.text }.take(120)
            loaded.value = true
        } catch (_: Exception) { }
    }
    LaunchedEffect(Unit) { reload() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        TextButton(onClick = onBack, modifier = Modifier.padding(bottom = 8.dp)) { Text("Back") }
        Text("Memory", style = MaterialTheme.typography.headlineSmall)
        Text(
            "What UnoOne was told to remember. A forget here edits the same memory the answers use.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp, bottom = 12.dp),
        )
        if (loaded.value && facts.value.isEmpty()) {
            Text(
                "Nothing remembered yet. Tell UnoOne \"remember that …\" in any conversation.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        facts.value.forEach { sentence ->
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(sentence, style = MaterialTheme.typography.bodyMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val gone = sentence
                            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launchSafely {
                                val reply = application?.livingMemoryService?.handle("forget that ${gone.trim()}")
                                if (reply != null) laneReply.value = reply
                                reload()
                            }
                        }) { Text("Forget this") }
                    }
                }
            }
        }
        laneReply.value?.let { reply ->
            Text(reply, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
        }
        if (loaded.value && facts.value.size > 1) {
            OutlinedButton(onClick = {
                val all = facts.value.toList()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launchSafely {
                    val stuck = mutableListOf<String>()
                    all.forEach {
                        // Final review P2-6: a row that refuses to forget stays visible with a word.
                        try {
                            val reply = application?.livingMemoryService?.handle("forget that ${it.trim()}")
                            if (reply?.startsWith("Which one") == true || reply?.startsWith("I don't remember") == true)
                                stuck.add(it)
                        } catch (_: Exception) { stuck.add(it) }
                    }
                    if (stuck.isNotEmpty()) laneReply.value = "These ${stuck.size} could not be forgotten; say them exactly:\n" +
                        stuck.joinToString("\n") { "• \"$it\"" }
                    reload()
                }
            }, Modifier.padding(top = 8.dp)) { Text("Forget everything (${facts.value.size})") }
        }
    }
}

private fun kotlinx.coroutines.CoroutineScope.launchSafely(block: suspend () -> Unit) =
    launch { try { block() } catch (_: Exception) { } }
