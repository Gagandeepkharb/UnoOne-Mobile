package com.unoone.agent.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.unoone.agent.background.AgentTaskScheduler
import com.unoone.agent.storage.dao.AgentTaskDao
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/**
 * The autonomous assistant's schedule sheet: create user-authored commands that run in the
 * background through the same verified lanes, and read every run's receipt (status + what the
 * run actually produced). One-shot tasks disable themselves; interval tasks show their next run.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScheduledTasksScreen(
    onBack: () -> Unit,
    dao: AgentTaskDao,
) {
    var tasks by remember { mutableStateOf<List<ScheduledTaskEntity>>(emptyList()) }
    LaunchedEffect(Unit) { dao.observeAll().collect { tasks = it } }
    var showEditor by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Scheduled tasks") }, navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "Back to chat" }) {
                    Text("←")
                }
            })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                text = { Text("New task") },
                icon = { Text("+") },
                onClick = { showEditor = true },
                modifier = Modifier.semantics { contentDescription = "Create a scheduled task" },
            )
        },
    ) { padding ->
        if (tasks.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(
                    "No scheduled tasks. Create one and UnoOne will run your exact command in the " +
                        "background through the same checks as a normal command, and record what actually happened.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                items(tasks, key = { it.id }) { task ->
                    Card(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text(task.title, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(task.instruction, style = MaterialTheme.typography.bodySmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val whenText = DateFormat.getDateTimeInstance().format(Date(task.nextRunAt))
                            Text(
                                buildString {
                                    append(if (task.intervalMillis > 0) "Repeats · next: " else "One-shot: ")
                                    append(if (task.enabled) whenText else "done")
                                    task.lastRunStatus?.let { append("  ·  last: ").append(it) }
                                },
                                style = MaterialTheme.typography.labelSmall,
                            )
                            task.lastReceipt?.let { receipt ->
                                Text("Receipt: $receipt", style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3, overflow = TextOverflow.Ellipsis)
                            }
                            Row {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            if (task.enabled) dao.disable(task.id)
                                            else dao.enable(task.id, System.currentTimeMillis())
                                            AgentTaskScheduler.rearm(context)
                                        }
                                    },
                                ) { Text(if (task.enabled) "Disable" else "Enable") }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            dao.delete(task.id)
                                            AgentTaskScheduler.rearm(context)
                                        }
                                    },
                                ) { Text("Delete") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        TaskEditorDialog(
            onDismiss = { showEditor = false },
            onCreate = { title, instruction, nextRunAt, intervalMillis ->
                scope.launch {
                    dao.insert(ScheduledTaskEntity(
                        id = UUID.randomUUID().toString(),
                        title = (if (title.isBlank()) instruction.lineSequence().firstOrNull() else title)
                            ?: instruction,
                        instruction = instruction,
                        nextRunAt = nextRunAt,
                        intervalMillis = intervalMillis,
                        createdAt = System.currentTimeMillis(),
                    ))
                    AgentTaskScheduler.rearm(context)
                }
                showEditor = false
            },
        )
    }
}

@Composable
private fun TaskEditorDialog(
    onDismiss: () -> Unit,
    onCreate: (title: String, instruction: String, nextRunAt: Long, intervalMillis: Long) -> Unit,
) {
    var instruction by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var repeatChoice by remember { mutableIntStateOf(0) }
    var runAt by remember { mutableLongStateOf(System.currentTimeMillis() + 15L * 60_000) }
    val now = remember { System.currentTimeMillis() }
    val intervals = listOf(0L, 15L * 60_000, 60L * 60_000, 24L * 60 * 60_000)
    val labels = listOf("One-shot", "Every 15 min", "Hourly", "Daily")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New scheduled task") },
        text = {
            Column {
                Text("Exact command UnoOne will run:", style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(
                    value = instruction,
                    onValueChange = { instruction = it },
                    placeholder = { Text("e.g. create note check the mailbox") },
                    modifier = Modifier.fillMaxWidth().semantics {
                        contentDescription = "The exact command text UnoOne will run in the background"
                    },
                    minLines = 2,
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    placeholder = { Text("Short label (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    labels.forEachIndexed { index, label ->
                        FilterChip(
                            selected = repeatChoice == index,
                            onClick = { repeatChoice = index },
                            label = { Text(label) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("In 15 min" to 15L * 60_000, "In 1 hour" to 60L * 60_000, "In 4 hours" to 4L * 60 * 60_000)
                        .forEach { (label, offset) ->
                            FilterChip(
                                selected = runAt - now == offset,
                                onClick = { runAt = now + offset },
                                label = { Text(label) },
                            )
                        }
                    val c = java.util.Calendar.getInstance()
                    c.add(java.util.Calendar.DAY_OF_YEAR, 1)
                    c.set(java.util.Calendar.HOUR_OF_DAY, 9); c.set(java.util.Calendar.MINUTE, 0)
                    c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
                    FilterChip(
                        selected = runAt == c.timeInMillis,
                        onClick = { runAt = c.timeInMillis },
                        label = { Text("Tomorrow 9 AM") },
                    )
                }
                val repeatSuffix = if (repeatChoice > 0) " · repeats ${labels[repeatChoice].lowercase()}" else ""
                Text(
                    "Runs at: ${DateFormat.getDateTimeInstance().format(Date(runAt))}$repeatSuffix",
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = instruction.isNotBlank(),
                onClick = { onCreate(title, instruction.trim(), runAt, intervals[repeatChoice]) },
            ) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}