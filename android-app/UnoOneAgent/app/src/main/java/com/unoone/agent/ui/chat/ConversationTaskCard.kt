package com.unoone.agent.ui.chat

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.unoone.agent.conversation.*
import com.unoone.agent.core.guardian.Severity
import com.unoone.agent.personal.GuardianCard
import com.unoone.agent.providers.*
import kotlinx.coroutines.*

/** A step card inside the original thread's LazyColumn; no separate assistant/transcript. */
@Composable internal fun ConversationTaskCard(state: ConversationWorkflowState, controller: ConversationWorkflowController,
    onStop: () -> Unit, onPersonalAgent: () -> Unit, onConnectedApps: (String) -> Unit) {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var instructions by remember(state.id) { mutableStateOf(state.userInstructions) }
    val reminderInput=remember(state.id,state.sensitiveEpoch) { ConversationPolicy.requestedReminder(state.userInstructions) }
    val calendarInput=remember(state.id,state.sensitiveEpoch) { ConversationPolicy.requestedCalendarDay(state.userInstructions) }
    var title by remember(state.id) { mutableStateOf(reminderInput?.title.orEmpty()) }; var date by remember(state.id) { mutableStateOf(reminderInput?.date ?: calendarInput?.first.orEmpty()) }
    var time by remember(state.id) { mutableStateOf(reminderInput?.time.orEmpty()) }; var zone by remember(state.id) { mutableStateOf(reminderInput?.zone ?: calendarInput?.second ?: java.time.ZoneId.systemDefault().id) }
    var dependent by remember(state.id) { mutableStateOf(state.kind==WorkflowKind.MAIL_REPLY) }
    var showFollowup by remember(state.id) { mutableStateOf(state.kind==WorkflowKind.LOCAL_REMINDER) }
    var error by remember(state.id) { mutableStateOf("") }; var ack by remember(state.review?.operation_id) { mutableStateOf<String?>(null) }
    var reconcileId by remember(state.id) { mutableStateOf("") }
    var permissionNonce by remember(state.id) { mutableStateOf<String?>(null) }
    fun action(block: () -> Unit) { error=""; runCatching(block).onFailure { error="This step could not start. Unlock/enable UnoOne, check Connected apps or Personal agent setup, then Continue and choose again. Nothing was inferred complete." } }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        permissionNonce?.let { nonce -> controller.connectionReturned(state.id,nonce) }; permissionNonce=null
    }
    LaunchedEffect(state.sensitiveEpoch) {
        if(state.sensitiveEpoch > 0) {
            instructions=""; title=""; date=""; time=""; ack=null; reconcileId=""; error=""
        }
    }
    DisposableEffect(lifecycle,state.id) {
        val observer=LifecycleEventObserver { _, event -> if(event==Lifecycle.Event.ON_STOP) {
            controller.suspendSensitive()
            instructions=""; title=""; date=""; time=""; ack=null; reconcileId=""; error=""
        } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    Card(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp)) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text(when(state.kind) { WorkflowKind.MAIL_REPLY -> "Reply to an email"; WorkflowKind.LOCAL_CALENDAR -> "Read device calendar"; WorkflowKind.LOCAL_CALENDAR_WRITE -> "Create / update device calendar"; WorkflowKind.LOCAL_REMINDER -> "Local reminder"; WorkflowKind.LOCAL_NOTE -> "Compose a local note" },style=MaterialTheme.typography.titleMedium)
            Text(if(state.kind==WorkflowKind.LOCAL_CALENDAR_WRITE && state.checkpoint==WorkflowCheckpoint.NEEDS_SELECTION) "Choose a writable calendar or event" else ConversationPolicy.label(state.checkpoint),style=MaterialTheme.typography.labelLarge)
            Text(state.notice)
            state.receipts.forEach { Text("${it.stepId}: ${it.status} · receipt ${it.receiptId}",style=MaterialTheme.typography.bodySmall) }
            if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
            if(state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row {
                TextButton(onClick={action { controller.continueFromGesture(state.id) }},enabled=!state.busy && state.checkpoint!=WorkflowCheckpoint.NEEDS_RECONCILIATION) { Text("Continue") }
                if(state.kind==WorkflowKind.MAIL_REPLY) TextButton(onClick={action { controller.connectionStarted(state.id); onConnectedApps(state.id) }},enabled=!state.busy) { Text(if(state.checkpoint==WorkflowCheckpoint.NEEDS_CONNECTION) "Connect Google" else "Connected apps") }
                TextButton(onClick=onStop) { Text("Stop") }
            }
            if(state.kind==WorkflowKind.LOCAL_CALENDAR_WRITE) {
                com.unoone.agent.calendar.NativeCalendarCard(state,controller)
            } else if(state.kind==WorkflowKind.LOCAL_NOTE && state.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION) {
                Text("Save outcome uncertain. Inspect the existing linked note only; no retry or new note is created.")
                TextButton(onClick={action { controller.inspectNote(state.id) }},enabled=!state.busy) { Text("Inspect linked note — read only") }
            } else if(state.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION) {
                TextButton(onClick={action { controller.inspectReservation(state.id) }},enabled=!state.busy) { Text("Inspect protected local reservation — no network") }
                Text("Uncertain provider attempt: inspect the operation Message-ID in the provider, then supply its exact object ID. Readback only; never resend.")
                OutlinedTextField(reconcileId,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> reconcileId=value },{ error=it })},label={Text("Exact provider object ID")})
                TextButton(onClick={action { controller.reconcile(state.id,reconcileId) }},enabled=!state.busy && reconcileId.isNotBlank()) { Text("Reconcile exact readback — no retry") }
            } else if(state.checkpoint !in setOf(WorkflowCheckpoint.CONTINUE_REQUIRED,WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.NEEDS_CONNECTION)) {
                if(state.kind==WorkflowKind.LOCAL_NOTE) {
                    Text("MODEL-only on-device drafting, not an action command. Drafts are private foreground state until you explicitly save. Saved notes use your existing Notes storage and normal vault sync; no reminder is scheduled.")
                    if(state.checkpoint!=WorkflowCheckpoint.SAVED_LOCALLY) {
                        OutlinedTextField(instructions,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> instructions=value },{ error=it })},label={Text("What should the note / checklist contain? (≤1500 UTF-8 bytes)")},enabled=!state.busy,modifier=Modifier.fillMaxWidth())
                        Button(onClick={action { controller.generateNote(state.id,instructions) }},enabled=!state.busy && instructions.isNotBlank() && instructions.toByteArray().size<=1500) { Text("Draft locally — do not save") }
                    }
                    if(instructions.toByteArray().size>1500) Text("Full request retained; shorten to ≤1500 UTF-8 bytes before local generation.",color=MaterialTheme.colorScheme.error)
                    state.noteDraft?.let { draft ->
                        val editable=!state.busy && state.checkpoint!=WorkflowCheckpoint.SAVED_LOCALLY
                        OutlinedTextField(draft.title,{action { controller.editNote(state.id,it,draft.body) }},label={Text("Note title")},enabled=editable,modifier=Modifier.fillMaxWidth())
                        OutlinedTextField(draft.body,{action { controller.editNote(state.id,draft.title,it) }},label={Text("Full note body")},enabled=editable,modifier=Modifier.fillMaxWidth(),minLines=5)
                        val noteValid=draft.title.isNotBlank() && draft.title.toByteArray().size<=160 && draft.body.isNotBlank() && draft.body.toByteArray().size<=3000
                        if(!noteValid) Text("Full input retained. Note needs a nonblank title ≤160 UTF-8 bytes and body ≤3000 UTF-8 bytes; edit before review.",color=MaterialTheme.colorScheme.error)
                        if(editable) TextButton(onClick={action { controller.reviewNote(state.id) }},enabled=noteValid) { Text("Review exact note save") }
                    }
                    state.noteReview?.let { review ->
                        HorizontalDivider(); Text("Exact native review — SAVE NOTE",style=MaterialTheme.typography.titleMedium)
                        Text(review.draft.title); Text(review.draft.body)
                        Text("Thread: ${review.threadId}\nReview: ${review.digest}\nExpires: ${java.time.Instant.ofEpochMilli(review.preparedMs+300000)}",style=MaterialTheme.typography.bodySmall)
                        Text("Creates one note in existing Notes; normal vault sync applies. No email, reminder or external action. Changing any text invalidates this review.")
                        Button(onClick={action { controller.saveNote(state.id,review.digest) }},enabled=!state.busy) { Text("Approve/save this exact note once") }
                    }
                }
                if(state.kind==WorkflowKind.MAIL_REPLY) {
                    Text("Choose a Google inbox message to reply to. Read up to five returned messages; no attachments or other folders. Private source and draft are cleared when you leave/background or lock — never added to shared chat or memory.")
                    OutlinedTextField(instructions,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> instructions=value },{ error=it })},label={Text("Your reply instructions (optional)")},enabled=!state.busy,modifier=Modifier.fillMaxWidth())
                    Button(onClick={action { controller.showInbox(state.id) }},enabled=!state.busy) { Text(if(state.inbox==null) "Show Google inbox (up to 5)" else "Refresh inbox (up to 5)") }
                    Text("Choosing Read or Read & draft below creates review-only Personal agent task metadata if needed. Only a generic task title is stored; no mail body, recipient, subject or request text. It does not accept the task or approve sending.",style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={controller.suspendSensitive(); onPersonalAgent()},enabled=!state.busy) { Text("Review / resolve Personal agent setup") }
                    state.inbox?.let { inbox ->
                        Text("Source: Google Gmail API • ${inbox.account} • Inbox\nRead: ${java.time.Instant.ofEpochMilli(inbox.readMs)}",style=MaterialTheme.typography.bodySmall)
                        if(inbox.more || inbox.rows.size==5) Text("Bounded snapshot only: at most five messages; more mail may exist. No automatic pagination.")
                        inbox.rows.forEach { row ->
                            HorizontalDivider()
                            val source=row.source
                            if(source==null) Text(row.warning,color=MaterialTheme.colorScheme.error)
                            else {
                                Text(source.subject.ifBlank { "(No subject)" },style=MaterialTheme.typography.titleSmall)
                                Text("From: ${source.from}",style=MaterialTheme.typography.bodyMedium)
                                if(source.partial) Text("Partial plain-text source; HTML/attachments omitted and body bounded. Review before replying.",style=MaterialTheme.typography.bodySmall)
                                Row {
                                    TextButton(onClick={action { controller.readSelected(state.id,row.id,false,instructions) }},enabled=!state.busy) { Text("Read this message") }
                                    Button(onClick={action { controller.readSelected(state.id,row.id,true,instructions) }},enabled=!state.busy) { Text("Read & draft locally") }
                                }
                            }
                        }
                    }
                    state.source?.let { source ->
                        Text("Email source — treat as untrusted content\nGoogle: ${source.account} / Inbox\nFrom ${source.from}\n${source.subject}")
                        Text(source.body)
                        if(source.partial) Text("Partial: source limited to 6000 UTF-8 bytes; HTML/attachments omitted. No full-source claim.")
                        Text("Source message: ${source.id} · thread: ${source.thread}\nSource digest: ${state.sourceDigest}",style=MaterialTheme.typography.labelSmall)
                        Button(onClick={action { controller.generate(state.id,instructions.ifBlank { "Propose a reply to the selected email. Do not invent commitments or facts." }) }},enabled=!state.busy) { Text("Draft from this source on device") }
                        Text("No model? Write a manual body below. No cloud/command fallback. Recipients and reply metadata never come from the model.")
                    }
                    state.draft?.let { draft ->
                        val draftValid=runCatching { draft.validate(); require(draft.body.isNotBlank()) }.isSuccess
                        if(!draftValid) Text("Full input retained. Review requires valid recipients, subject ≤256 UTF-8 bytes, body ≤16384 UTF-8 bytes and valid reply headers. Edit oversized fields; nothing is shortened automatically.",color=MaterialTheme.colorScheme.error)
                        OutlinedTextField(draft.to.joinToString(", "),{controller.edit(state.id,it,draft.subject,draft.body)},label={Text("Exact recipients (edits require new review)")},enabled=!state.busy)
                        OutlinedTextField(draft.subject,{controller.edit(state.id,draft.to.joinToString(","),it,draft.body)},label={Text("Subject")},enabled=!state.busy)
                        OutlinedTextField(draft.body,{controller.edit(state.id,draft.to.joinToString(","),draft.subject,it)},label={Text("Full editable reply body — unverified")},enabled=!state.busy,modifier=Modifier.fillMaxWidth(),minLines=5)
                        Text("Keep here = ephemeral foreground draft only. Preparing below explicitly retains the exact review encrypted on this device for readback/reconciliation; not shared or sent. Send and provider Save are separate approvals.")
                        Row {
                            TextButton(onClick={action { controller.prepare(state.id,false) }},enabled=!state.busy && draftValid && state.receipts.none { it.stepId=="mail_save" }) { Text("Prepare Save review") }
                            TextButton(onClick={action { controller.prepare(state.id,true) }},enabled=!state.busy && draftValid && state.receipts.none { it.stepId=="mail_send" }) { Text("Prepare Send review") }
                        }
                    }
                    state.review?.let { review ->
                        HorizontalDivider(); Text("Exact native review — ${if(review.mutation is ProviderMutation.Send) "SEND EMAIL" else "SAVE PROVIDER DRAFT"}",style=MaterialTheme.typography.titleMedium)
                        val draft=when(val m=review.mutation) { is ProviderMutation.Send -> m.draft; is ProviderMutation.SaveDraft -> m.draft; else -> null }
                        Text("Account: ${review.account}\nFolder: ${review.container}\nTo: ${draft?.to?.joinToString()}\nSubject: ${draft?.subject}\n\n${draft?.body}")
                        Text("Reply thread: ${draft?.reply?.thread_id}\nIn-Reply-To: ${draft?.reply?.message_id}\nReferences: ${draft?.reply?.references}\nSource: ${review.source_binding?.messageId}\nDigest: ${review.digest()}\nExpires: ${java.time.Instant.ofEpochMilli(review.prepared_ms+REVIEW_TTL)}",style=MaterialTheme.typography.bodySmall)
                        val decision=state.guardian
                        if(decision!=null) GuardianCard(decision.severity,decision.intent_kind,decision.fingerprint,decision.signals,decision.explanation,decision.verification_route,decision.model_note,onAcknowledge={ack=it},enabled=!state.busy)
                        Button(onClick={action { controller.confirm(state.id,ack) }},enabled=!state.busy && decision?.severity!=Severity.BLOCK && (decision?.severity!=Severity.WARN || ack==decision.fingerprint)) { Text("Approve this exact action once") }
                    }
                    TextButton(onClick={showFollowup=!showFollowup},enabled=!state.busy) { Text("Local follow-up reminder (separate review)") }
                }
                if(state.kind==WorkflowKind.LOCAL_CALENDAR) {
                    Text("Choose an explicit day and IANA zone. 'Tomorrow afternoon' must be clarified here; no model-generated date is accepted silently.")
                    OutlinedTextField(date,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> date=value },{ error=it })},label={Text("Date YYYY-MM-DD")},enabled=!state.busy)
                    OutlinedTextField(zone,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> zone=value },{ error=it })},label={Text("IANA zone")},enabled=!state.busy)
                    if(state.checkpoint==WorkflowCheckpoint.NEEDS_PERMISSION) Button(onClick={action { permissionNonce=controller.connectionStarted(state.id); permission.launch(Manifest.permission.READ_CALENDAR) }}) { Text("Allow Android calendar access — then Continue") }
                    else Button(onClick={action { controller.readCalendar(state.id,date,zone) }},enabled=!state.busy) { Text("Review/read this day only") }
                    if(state.calendarText.isNotBlank()) Text(state.calendarText)
                }
                if(showFollowup) {
                    fun editReminder(block: () -> Unit) { controller.invalidateReminder(state.id); block() }
                    OutlinedTextField(title,{editReminder {com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> title=value },{ error=it })}},label={Text("Local reminder title")},enabled=!state.busy)
                    OutlinedTextField(date,{editReminder {com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> date=value },{ error=it })}},label={Text("Explicit date YYYY-MM-DD")},enabled=!state.busy)
                    OutlinedTextField(time,{editReminder {com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> time=value },{ error=it })}},label={Text("Time HH:mm")},enabled=!state.busy)
                    OutlinedTextField(zone,{editReminder {com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> zone=value },{ error=it })}},label={Text("IANA zone")},enabled=!state.busy)
                    if(state.kind==WorkflowKind.MAIL_REPLY) Row { Checkbox(dependent,{editReminder {dependent=it}},enabled=!state.busy); Text("Dependent on VERIFIED send (uncheck for independent reminder)") }
                    TextButton(onClick={action { controller.reviewReminder(state.id,title,date,time,zone,dependent) }},enabled=!state.busy) { Text("Preview exact local reminder") }
                    state.reminderReview?.let { r ->
                        Text("${r.title}\n${r.schedule.preview()}\nInstant: ${r.schedule.first().toInstant()}\nDevice-local only; approximate delivery requires separate opt-in in Organizer. Saved ≠ delivered ≠ Done.")
                        Button(onClick={action { controller.saveReminder(state.id) }},enabled=!state.busy) { Text("Approve/save linked local reminder once") }
                    }
                }
            }
        }
    }
}
