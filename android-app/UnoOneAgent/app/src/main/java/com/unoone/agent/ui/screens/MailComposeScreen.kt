package com.unoone.agent.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.organizer.OrganizerMailApp
import com.unoone.agent.organizer.ReminderRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class MailReview(val draft: MailDraft, val generation: Long, val apps: List<OrganizerMailApp>) {
    fun valid(current: MailDraft, epoch: Long, resumed: Boolean, enabled: Boolean) =
        resumed && enabled && generation == epoch && draft == current && draft.error() == null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MailComposeScreen(initial: MailDraft = MailDraft(), source: String? = null, onEdit: (MailDraft) -> Unit = {}, onClose: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    // Deliberately never serialize draft text, approvals or temporary URIs into saved state.
    var draft by remember { mutableStateOf(initial) }
    // Keep text and the temporary URI in the destination ViewModel only. Review authority,
    // picker epoch and pending external actions never survive recreation.
    fun edit(value: MailDraft) { draft = value; onEdit(value) }
    var review by remember { mutableStateOf<MailReview?>(null) }
    var picking by remember { mutableStateOf<Long?>(null) }
    var notice by remember { mutableStateOf("") }
    var discard by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(true) }
    fun resumed() = active && lifecycle.currentState == Lifecycle.State.RESUMED
    fun close() { active = false; review = null; picking = null; onClose() }
    fun back() {
        when {
            review != null -> review = null
            draft != MailDraft() -> discard = true
            else -> close()
        }
    }
    BackHandler { back() }
    LifecycleResumeEffect(Unit) { onPauseOrDispose { review = null } }
    DisposableEffect(Unit) {
        val stop = GlobalTaskCancellation.register(scope) { owner ->
            owner.launch { review = null; picking = null; notice = "Stopped. Review again to continue." }
        }
        onDispose { active = false; stop.close() }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val epoch = picking
        if (epoch == null && active && uri != null) {
            notice = "That selection expired. Select the attachment again before reviewing."
        }
        if (epoch != null && active) {
            if (uri == null || epoch != GlobalTaskCancellation.generation || !AgentRuntimeGate.isEnabled()) {
                picking = null
                notice = "No new attachment selected."
            } else scope.launch {
                val file = withContext(Dispatchers.IO) { runCatching { pickedAttachment(context, uri) }.getOrNull() }
                if (active && picking == epoch) {
                    picking = null
                    if (epoch == GlobalTaskCancellation.generation && AgentRuntimeGate.isEnabled() && file != null) {
                        edit(draft.copy(attachment = file))
                        notice = ""
                    } else notice = "Could not attach that document. Please select it again."
                }
            }
        }
    }
    fun revise(value: MailDraft) { review = null; edit(value); notice = "" }
    fun requestReview() {
        if (!resumed() || picking != null || discard) return
        val epoch = GlobalTaskCancellation.generation
        notice = draft.error() ?: when {
            !AgentRuntimeGate.isEnabled() -> "UnoOne is disabled."
            else -> {
                val apps = runCatching { mailTargets(context, draft.attachment) }.getOrDefault(emptyList())
                if (apps.isEmpty()) "No compatible email app found. Install one or try without an attachment."
                else { review = MailReview(draft, epoch, apps); "" }
            }
        }
    }
    fun open(snapshot: MailReview, app: OrganizerMailApp) {
        if (review !== snapshot || discard || picking != null) return
        review = null // consume before launch, including on failures and rapid repeat taps
        notice = try {
            check(!com.unoone.agent.privacy.OfflineOnly.isOn(context)) { "Offline only" }
            check(snapshot.valid(draft, GlobalTaskCancellation.generation, resumed(), AgentRuntimeGate.isEnabled()))
            check(app in snapshot.apps && app in mailTargets(context, snapshot.draft.attachment))
            val intent = snapshot.draft.handoffIntent(app.packageName)
            check(intent.resolveActivity(context.packageManager) != null)
            ReminderRuntime.reviewedHandoff(context, snapshot.generation) {
                check(resumed() && snapshot.draft == draft && snapshot.draft.attachment?.hasReadGrant(context) != false)
                context.startActivity(intent)
            }
            "Email app requested. UnoOne cannot verify whether you sent the message."
        } catch (_: Exception) {
            if (com.unoone.agent.privacy.OfflineOnly.isOn(context)) "Offline only is on. Draft not shared." else "Could not open the draft. Check the app and attachment, then review again."
        }
    }
    if (discard) AlertDialog(onDismissRequest = { discard = false }, title = { Text("Discard this draft?") },
        confirmButton = { TextButton(onClick = { close() }) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep editing") } })
    val snapshot = review
    Scaffold(topBar = {
        TopAppBar(title = { Text(if (snapshot == null) "Compose email" else "Review email") }, navigationIcon = {
            IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        })
    }) { inner ->
        key(snapshot) {
            Column(Modifier.padding(inner).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (source != null) Text("From the inbox of $source. Check the sender and sending account. This is a new draft to the displayed From address, not a verified in-thread reply.")
                if (notice.isNotEmpty()) Text(notice, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (snapshot == null) {
                    Text("Only the email app you choose will receive this draft. This draft stays in memory across rotation and theme changes. It is lost if Android ends UnoOne.")
                    OutlinedTextField(draft.to, { revise(draft.copy(to = it.trim())) }, Modifier.fillMaxWidth(),
                        label = { Text("To") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                    OutlinedTextField(draft.subject, { revise(draft.copy(subject = it)) }, Modifier.fillMaxWidth(),
                        label = { Text("Subject") }, singleLine = true)
                    OutlinedTextField(draft.body, { revise(draft.copy(body = it)) }, Modifier.fillMaxWidth(),
                        label = { Text("Message") }, minLines = 5, maxLines = 12)
                    draft.attachment?.let {
                        Text("Attachment: ${it.name} (${it.mime})")
                        TextButton(enabled = picking == null, onClick = { revise(draft.copy(attachment = null)) }) { Text("Remove attachment") }
                    }
                    OutlinedButton(enabled = picking == null, onClick = {
                        if (resumed() && picking == null && review == null && !discard) {
                            val epoch = GlobalTaskCancellation.generation
                            picking = epoch
                            try {
                                ReminderRuntime.reviewedHandoff(context, epoch) { picker.launch(arrayOf("*/*")) }
                            } catch (_: Exception) { picking = null; notice = "Document picker unavailable or stopped." }
                        }
                    }) { Text(if (picking != null) "Selecting…" else if (draft.attachment == null) "Attach a document" else "Replace attachment") }
                    Button(enabled = picking == null, onClick = { requestReview() }) { Text("Review email") }
                } else {
                    val item = snapshot.draft
                    Text("To: ${item.to}", style = MaterialTheme.typography.titleMedium)
                    Text("Subject: ${item.subject}")
                    Text(item.body)
                    Text(item.attachment?.let { "Attachment: ${it.name} (${it.mime}) • temporary read access" } ?: "No attachment")
                    TextButton(onClick = { review = null }) { Text("Edit draft") }
                    Text("Choose a trusted app to receive the draft. Check the sending account, recipient, text and file there before you tap Send. Some apps omit fields.")
                    snapshot.apps.forEach { app ->
                        Button(onClick = { open(snapshot, app) }) { Text("Open in ${app.label}\n${app.packageName}") }
                    }
                }
            }
        }
    }
}
