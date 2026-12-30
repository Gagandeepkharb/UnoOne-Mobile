package com.unoone.agent.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.di.DatabaseProvider
import com.unoone.agent.organizer.LocalOrganizer
import com.unoone.agent.organizer.ReminderPolicy
import kotlinx.coroutines.launch
import java.time.ZoneId

/** A handoff, never an inferred completion. Free text only seeds an editable inert title. */
@Composable
internal fun OrganizerRequestDialog(request: OrganizerIntentPolicy.Request, onDismiss: () -> Unit, onOpenOrganizer: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val generation = remember(request) { GlobalTaskCancellation.generation }
    var title by remember(request) { mutableStateOf(request.reminderTitle.take(160)) }
    var date by remember(request) { mutableStateOf("") }
    var time by remember(request) { mutableStateOf("") }
    var zone by remember(request) { mutableStateOf(ZoneId.systemDefault().id) }
    var message by remember(request) { mutableStateOf("") }
    var busy by remember(request) { mutableStateOf(false) }
    var saved by remember(request) { mutableStateOf(false) }
    val reminder = request.kind == OrganizerIntentPolicy.Kind.REMINDER
    val schedule = remember(date, time, zone) { runCatching { ReminderPolicy.parse(date, time, zone, "NONE") }.getOrNull() }
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (reminder) "Review local reminder" else "Open local organizer") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Your request: ${request.original}")
                if (reminder && !saved) {
                    Text("No reminder is saved yet. Dates are not inferred from prose. Edit the title and choose an explicit future time; notification delivery needs separate opt-in in Organizer.")
                    OutlinedTextField(title, { if (it.length <= 160) title = it }, enabled = !busy, label = { Text("Reminder title (not a command)") })
                    OutlinedTextField(date, { date = it }, enabled = !busy, label = { Text("Date YYYY-MM-DD") })
                    OutlinedTextField(time, { time = it }, enabled = !busy, label = { Text("Time HH:mm (24-hour)") })
                    OutlinedTextField(zone, { zone = it }, enabled = !busy, label = { Text("Timezone") })
                    Text(schedule?.preview() ?: "Enter date/time/timezone to preview. One-time reminder.")
                } else if (!reminder) {
                    Text(when (request.kind) {
                        OrganizerIntentPolicy.Kind.MORNING -> "Choose Morning briefing in Organizer for a read-only local-day snapshot. Unavailable sources remain unavailable."
                        OrganizerIntentPolicy.Kind.EVENING -> "Choose Evening review in Organizer. Only your explicit Done actions count as completed; no automatic carryover."
                        else -> "Review reminders, calendar and captured notifications in Organizer. Nothing has been scheduled or completed from this request."
                    })
                }
                if (message.isNotBlank()) Text(message)
            }
        },
        confirmButton = {
            if (reminder && !saved) TextButton(enabled = !busy && schedule != null && title.isNotBlank(), onClick = {
                val selected = schedule ?: return@TextButton
                busy = true
                scope.launch {
                    try {
                        check(AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation)
                        message = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val service = LocalOrganizer(context, DatabaseProvider.getDatabase(context))
                            check(AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation)
                            service.save(title, selected, expectedGeneration = generation)
                        }
                        saved = true
                    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { message = "Could not verify save. Check future date/time, enabled state and Organizer before retrying." }
                    finally { busy = false }
                }
            }) { Text("Save reviewed reminder") }
            else TextButton(onClick = { onDismiss(); onOpenOrganizer() }) { Text("Open organizer") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(if (saved) "Done" else "Cancel") } })
}
