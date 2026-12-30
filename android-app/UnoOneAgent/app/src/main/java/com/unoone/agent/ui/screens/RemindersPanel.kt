package com.unoone.agent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.unoone.agent.life.Keeper
import com.unoone.agent.life.KeeperService
import com.unoone.agent.life.WhenParser
import com.unoone.agent.organizer.ReminderBoard
import com.unoone.agent.organizer.ReminderRecurrence
import com.unoone.agent.storage.entity.LocalReminderEntity
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the owner can do with a reminder from the screen. Every one goes through the same engine a sentence does. */
class ReminderActions(
    val done: (LocalReminderEntity) -> Unit,
    val snooze: (LocalReminderEntity, minutes: Long) -> Unit,
    val edit: (LocalReminderEntity) -> Unit,
    val delete: (LocalReminderEntity) -> Unit,
    val cancelWaiting: (KeeperService.Waiting) -> Unit,
)

@Composable
internal fun SectionTitle(text: String, count: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 2.dp).semantics { heading() }, verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (count != null) Text("  $count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
    }
}

/** The line at the top: is a reminder really going to reach the owner — and one button when it is not. */
@Composable
internal fun ReminderStatus(text: String, healthy: Boolean, actionLabel: String?, onAction: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = if (healthy) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.errorContainer)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                color = if (healthy) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer)
            if (actionLabel != null) FilledTonalButton(onClick = onAction, modifier = Modifier.padding(start = 8.dp)) { Text(actionLabel) }
        }
    }
}

/** One sentence in, one reminder out. The same reader as the conversation and the wake word. */
@Composable
internal fun QuickAdd(text: String, onText: (String) -> Unit, enabled: Boolean, onAdd: () -> Unit) {
    // The words stay in the box until the reminder is really saved, so a question back ("When?") never loses them.
    fun submit() { if (text.isNotBlank()) onAdd() }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(text, { if (it.length <= 300) onText(it) }, Modifier.weight(1f), enabled = enabled, singleLine = true,
            label = { Text("Remind me to…") }, placeholder = { Text("call the bank tomorrow at 5") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }))
        Button(onClick = { submit() }, enabled = enabled && text.isNotBlank(), modifier = Modifier.padding(start = 8.dp)) { Text("Add") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderCard(item: ReminderBoard.Item, enabled: Boolean, actions: ReminderActions) {
    val row = item.row
    var snoozeOpen by remember(row.id) { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (item.open) 1f else 0.6f))
            Text(item.whenLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 2.dp))
            item.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.padding(top = 2.dp)) }
            FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.open) {
                    FilledTonalButton(enabled = enabled, onClick = { actions.done(row) }) { Text(if (row.recurrence == "NONE") "Done" else "Done for now") }
                    Box {
                        OutlinedButton(enabled = enabled, onClick = { snoozeOpen = true }) { Text("Later") }
                        DropdownMenu(expanded = snoozeOpen, onDismissRequest = { snoozeOpen = false }) {
                            for ((label, minutes) in SNOOZES) DropdownMenuItem(text = { Text(label) }, onClick = { snoozeOpen = false; actions.snooze(row, minutes) })
                        }
                    }
                }
                TextButton(enabled = enabled, onClick = { actions.edit(row) }) { Text(if (item.open) "Change" else "Use again") }
                TextButton(enabled = enabled, onClick = { actions.delete(row) }) { Text("Delete") }
            }
        }
    }
}
private val SNOOZES = listOf("In 10 minutes" to 10L, "In 1 hour" to 60L, "In 3 hours" to 180L, "In 24 hours" to 1440L)

@Composable
internal fun WaitingCard(w: KeeperService.Waiting, enabled: Boolean, onCancel: () -> Unit) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), elevation = CardDefaults.cardElevation(1.dp)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(w.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(Keeper.whenText(w.trigger).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
            TextButton(enabled = enabled, onClick = onCancel) { Text("Cancel") }
        }
    }
}

/** The whole board, for a LazyColumn: what needs the owner, today, tomorrow, later, waiting, finished. */
internal fun LazyListScope.remindersBoard(
    sections: List<Pair<ReminderBoard.Section, List<ReminderBoard.Item>>>, waiting: List<KeeperService.Waiting>,
    enabled: Boolean, showFinished: Boolean, onToggleFinished: () -> Unit, actions: ReminderActions, unoOneOff: Boolean = false,
) {
    val open = sections.filter { it.first != ReminderBoard.Section.FINISHED }
    val finished = sections.firstOrNull { it.first == ReminderBoard.Section.FINISHED }?.second.orEmpty()
    if (open.isEmpty() && waiting.isEmpty()) item(key = "empty") {
        Text(if (unoOneOff) ReminderBoard.OFF_EMPTY else ReminderBoard.EMPTY, Modifier.padding(vertical = 20.dp), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
    }
    for ((section, list) in open) {
        item(key = "h-${section.name}") { SectionTitle(section.title, list.size) }
        items(list, key = { it.row.id }) { ReminderCard(it, enabled, actions) }
    }
    if (waiting.isNotEmpty()) {
        item(key = "h-waiting") { SectionTitle("Waiting for something", waiting.size) }
        items(waiting, key = { "w-${it.id}" }) { w -> WaitingCard(w, enabled) { actions.cancelWaiting(w) } }
    }
    if (finished.isNotEmpty()) {
        item(key = "h-finished") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { SectionTitle(ReminderBoard.Section.FINISHED.title, finished.size) }
                TextButton(onClick = onToggleFinished) { Text(if (showFinished) "Hide finished" else "Show finished") }
            }
        }
        if (showFinished) items(finished, key = { it.row.id }) { ReminderCard(it, enabled, actions) }
    }
}

/**
 * Make or change a reminder by hand: what, which day, what time, how often — picked, never typed as codes.
 * The line at the bottom always says, in words, exactly when it will ring.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ReminderEditor(
    editing: LocalReminderEntity?, zone: ZoneId, busy: Boolean, error: String, initialTitle: String = "",
    /** [whenChanged] is false when only the words were edited: then the time, repeat and anchor day are left exactly as they were. */
    onSave: (title: String, date: LocalDate, time: LocalTime, repeat: ReminderRecurrence, whenChanged: Boolean) -> Unit, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val start = remember(editing) {
        val at = editing?.let { LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.dueAt), zone) }
        // A repeating reminder shows the time it repeats at, not a one-off "later" it may have been moved to.
        val repeatsAt = editing?.takeIf { it.recurrence != "NONE" }?.let { runCatching { LocalTime.parse(it.localTime) }.getOrNull() }
        (at?.takeIf { it.isAfter(LocalDateTime.now(zone)) } ?: LocalDateTime.now(zone).plusHours(1)).withSecond(0).withNano(0)
            .let { if (repeatsAt != null) it.toLocalDate().atTime(repeatsAt) else it }
    }
    var whenChanged by remember(editing) { mutableStateOf(editing == null) }
    var title by remember(editing, initialTitle) { mutableStateOf(editing?.title ?: initialTitle) }
    var date by remember(editing) { mutableStateOf(start.toLocalDate()) }
    var time by remember(editing) { mutableStateOf(start.toLocalTime()) }
    var repeat by remember(editing) { mutableStateOf(editing?.let { runCatching { ReminderRecurrence.valueOf(it.recurrence) }.getOrNull() } ?: ReminderRecurrence.NONE) }
    val at = date.atTime(time)
    val now = LocalDateTime.now(zone)
    val ahead = at.isAfter(now) || !whenChanged // only the words are being changed: its time is not being set here
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (editing == null) "New reminder" else "Change reminder") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { if (it.length <= Keeper.MAX_TITLE) title = it }, Modifier.fillMaxWidth(), enabled = !busy, label = { Text("What to remember") })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !busy, onClick = {
                        android.app.DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); whenChanged = true }, date.year, date.monthValue - 1, date.dayOfMonth)
                            .apply { datePicker.minDate = System.currentTimeMillis() - 1000 }.show()
                    }) { Text("Day: " + date.format(DAY)) }
                    OutlinedButton(enabled = !busy, onClick = {
                        android.app.TimePickerDialog(context, { _, h, m -> time = LocalTime.of(h, m); whenChanged = true }, time.hour, time.minute, false).show()
                    }) { Text("Time: " + WhenParser.clock(time)) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((value, label) in REPEATS) FilterChip(selected = repeat == value, enabled = !busy, onClick = { if (repeat != value) { repeat = value; whenChanged = true } }, label = { Text(label) })
                }
                Text(if (!whenChanged) "Its time stays as it is. Pick a day, time or repeat to change that."
                    else if (ahead) "Rings ${WhenParser.say(at, now)}" + (ReminderBoard.repeatWords(repeat.name)?.let { ", then $it" } ?: "") + "."
                    else "That time has passed. Pick a time that is still ahead.",
                    style = MaterialTheme.typography.bodyMedium, color = if (ahead) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = { Button(enabled = !busy && ahead && title.isNotBlank(), onClick = { onSave(title.trim(), date, time, repeat, whenChanged) }) { Text(if (busy) "Saving…" else "Save") } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Cancel") } })
}
private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH)
private val REPEATS = listOf(ReminderRecurrence.NONE to "Once", ReminderRecurrence.DAILY to "Every day", ReminderRecurrence.WEEKDAYS to "Weekdays",
    ReminderRecurrence.WEEKLY to "Every week", ReminderRecurrence.MONTHLY to "Every month")

@Composable
internal fun MoreTools(open: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { SectionTitle("More") }
        AssistChip(onClick = onToggle, label = { Text(if (open) "Hide briefings, contacts and mail" else "Briefings, contacts and mail") })
    }
}
