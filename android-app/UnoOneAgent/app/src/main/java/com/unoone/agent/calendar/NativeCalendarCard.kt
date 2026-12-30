package com.unoone.agent.calendar

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.unoone.agent.conversation.*
import java.time.*

/** Rendered INSIDE the existing conversation task card, never a second assistant or web form. */
@Composable internal fun NativeCalendarCard(state: ConversationWorkflowState, controller: ConversationWorkflowController) {
    val editor=state.calendarEditor
    var error by remember(state.id,state.sensitiveEpoch) { mutableStateOf("") }
    var title by remember(state.id,state.sensitiveEpoch,editor.original) { mutableStateOf(editor.original?.fields?.title.orEmpty()) }
    var zone by remember(state.id,state.sensitiveEpoch,editor.original) { mutableStateOf(editor.original?.fields?.zone ?: ZoneId.systemDefault().id) }
    fun local(value: Long?) = value?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of(zone)).toLocalDateTime().toString() }.orEmpty()
    var start by remember(state.id,state.sensitiveEpoch,editor.original) { mutableStateOf(local(editor.original?.fields?.start)) }
    var end by remember(state.id,state.sensitiveEpoch,editor.original) { mutableStateOf(local(editor.original?.fields?.end)) }
    var day by remember(state.id,state.sensitiveEpoch,editor.selected) { mutableStateOf("") }
    var nonce by remember(state.id) { mutableStateOf<String?>(null) }
    fun action(block: ()->Unit) { error=""; runCatching(block).onFailure { error="Not started. Check permissions, exact title/date/time/zone and selection; DST gaps/overlaps are not accepted. No inferred success." } }
    fun changed(block: ()->Unit) { controller.invalidateCalendarReview(state.id); block() }
    fun fields()=NativeCalendarPolicy.parse(title,start,end,zone)
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        nonce?.let { controller.connectionReturned(state.id,it) }; nonce=null
    }
    val uncertain=state.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION
    val active=!state.busy && state.checkpoint !in setOf(WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.CONTINUE_REQUIRED,WorkflowCheckpoint.SAVED_LOCALLY,WorkflowCheckpoint.NEEDS_RECONCILIATION)
    Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
        Text("Native device calendar • offline provider operations • no Google/Graph sign-in required. Existing account calendars may sync later through Android. Saving here does not verify cloud sync, book a meeting or send invitations.")
        Text("Native writes require a successful explicitly approved bounded support check for this exact provider/build. Public applyBatch is not a transaction guarantee. Read-only work is unaffected. Real-phone validation remains pending until you run the check; no all-OEM claim.")
        Text("Check calendar write support: in your calendar app manually create a disposable timed, nonrecurring past event titled exactly ‘UnoOne calendar test’, with no attendees, reminders, description or location. Then list and select that exact event below. UnoOne never creates or chooses a test record automatically.")
        Text("READ access: ${if(controller.calendarReadReady()) "granted" else "missing"} · WRITE access: ${if(controller.calendarWriteReady()) "granted" else "missing"}. Permission grants are not write approvals.")
        if(error.isNotEmpty()) Text(error,color=MaterialTheme.colorScheme.error)
        if(!controller.calendarReadReady()) TextButton(onClick={action { nonce=controller.calendarPermissionStarted(state.id,false); permission.launch(Manifest.permission.READ_CALENDAR) }},enabled=!state.busy) { Text("Allow READ calendar — then Continue") }
        if(!controller.calendarWriteReady() && !uncertain) TextButton(onClick={action { nonce=controller.calendarPermissionStarted(state.id,true); permission.launch(Manifest.permission.WRITE_CALENDAR) }},enabled=active) { Text("Allow WRITE for this calendar request — then Continue") }
        if(state.checkpoint==WorkflowCheckpoint.SAVED_LOCALLY) TextButton(onClick={action { controller.inspectNativeCalendar(state.id) }},enabled=!state.busy && controller.calendarReadReady()) { Text("Inspect known native record / support evidence — read only") }
        if(uncertain) {
            Text("No retry. This read-only inspection uses only the saved operation and known returned native event URI. If the URI was lost in a crash, inspect your device calendar manually; UnoOne cannot safely infer which event was created.")
            Button(onClick={action { controller.inspectNativeCalendar(state.id) }},enabled=!state.busy && controller.calendarReadReady()) { Text("Inspect native record — never repeat write") }
        }
        if(active) {
            TextButton(onClick={action { controller.loadNativeCalendars(state.id) }},enabled=controller.calendarReadReady()) { Text("List actual writable device calendars") }
            if(editor.calendars.isNotEmpty()) Text("Choose a calendar — none is selected by default:")
            editor.calendars.forEach { calendar ->
                TextButton(onClick={action { controller.selectNativeCalendar(state.id,calendar.id) }}) { Text("${if(editor.selected==calendar) "Selected: " else "Choose: "}${calendar.name} • ${calendar.account} (${calendar.accountType}) • ID ${calendar.id}") }
            }
            editor.selected?.let { calendar ->
                Text("Target: ${calendar.name}\nAccount: ${calendar.account} (${calendar.accountType})\nCalendar ID: ${calendar.id}")
                TextButton(onClick={action { controller.selectNativeEvent(state.id,null) }}) { Text("Create new single timed event") }
                OutlinedTextField(day,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> day=value },{ error=it })},label={Text("Existing event day YYYY-MM-DD")})
                TextButton(onClick={action { controller.listNativeEvents(state.id,day,zone) }}) { Text("List this calendar's supported events to edit") }
                editor.events.forEach { event ->
                    TextButton(onClick={action { controller.selectNativeEvent(state.id,event.id) }}) { Text("Select event ${event.id}: ${event.fields.display()}") }
                }
                TextButton(onClick={action { controller.reviewCalendarSupport(state.id) }},enabled=controller.calendarWriteReady() && editor.original!=null) { Text("Check calendar write support") }
                Text(if(editor.original==null) "CREATE — no attendees, invitations, recurrence or all-day events." else "UPDATE event ${editor.original.id} — title/start/end/zone only. Description, location and other fields are preserved. Recurring/attendee/changed records are refused; sync-backed updates require complete native attendee information and the same organizer account.")
                OutlinedTextField(title,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> changed { title=value } },{ error=it })},label={Text("Exact title")},modifier=Modifier.fillMaxWidth())
                OutlinedTextField(start,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> changed { start=value } },{ error=it })},label={Text("Start YYYY-MM-DDTHH:mm")},modifier=Modifier.fillMaxWidth())
                OutlinedTextField(end,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> changed { end=value } },{ error=it })},label={Text("End YYYY-MM-DDTHH:mm")},modifier=Modifier.fillMaxWidth())
                OutlinedTextField(zone,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> changed { zone=value } },{ error=it })},label={Text("IANA time zone")},modifier=Modifier.fillMaxWidth())
                Text("Times are your explicit native inputs, never model authority. DST gaps and ambiguous overlaps require correction. Maximum duration/window: seven days.")
                TextButton(onClick={action { controller.checkNativeAvailability(state.id,fields()) }}) { Text("Check bounded selected-calendar conflicts") }
                TextButton(onClick={action { controller.reviewNativeCalendar(state.id,fields()) }},enabled=controller.calendarWriteReady()) { Text("Prepare exact native ${if(editor.original==null) "create" else "update"} review") }
            }
        }
        when(val availability=editor.availability) {
            is CalendarAvailability.Unknown -> Text(availability.reason)
            is CalendarAvailability.Scoped -> {
                Text("Snapshot of ${availability.calendar.name} / ${availability.calendar.account}\nWindow ${Instant.ofEpochMilli(availability.from)} → ${Instant.ofEpochMilli(availability.until)}\nRead at ${Instant.ofEpochMilli(availability.observed)}")
                Text("${availability.conflicts.size} overlapping busy intervals in this calendar only. Other calendars/attendees are unknown. Not a reservation; snapshot can change.")
                availability.suggestions.forEach { slot -> Text("Candidate only: ${Instant.ofEpochMilli(slot.start).atZone(ZoneId.of(zone))} → ${Instant.ofEpochMilli(slot.end).atZone(ZoneId.of(zone))}") }
            }
            null -> Unit
        }
        editor.probeReview?.let { probe ->
            val r=probe.base
            HorizontalDivider()
            Text("Approve bounded calendar support check",style=MaterialTheme.typography.titleMedium)
            Text("I manually created and selected this disposable test event. This approval permits only two bounded batches against this exact record — not ordinary calendar writes.")
            Text("Target event: ${r.original?.id}\nCalendar: ${r.calendar.name} (ID ${r.calendar.id})\nAccount: ${r.calendar.account} (${r.calendar.accountType})\n${r.fields.display()}")
            Text("Positive control: assert calendar/account and zero attendees, compare-and-set the exact original snapshot to a temporary title, assert the marker, compare-and-set back, assert original. Then read back every captured public field. Rollback test: same prefix through marker assertion, then a uniquely identified intentional assertion failure; require exact original readback. Any other failure means NOT qualified.")
            Text("Temporary PUBLIC title: ${probe.marker}\nIntentional failure sentinel: ${probe.failureToken}\nAndroid may sync intermediate changes. A nontransactional provider, crash or failed restore may leave the changed title. Manually inspect the known event if anything fails. No automatic cleanup/retry and no overwriting concurrent edits. Stop cannot undo dispatched writes.")
            Text("Provider identity (authority, package/component, version, signing certificate SHA-256, OS/app build):\n${probe.providerIdentity}",style=MaterialTheme.typography.bodySmall)
            Text("Original public snapshot backup:\n${r.original?.snapshot?.toSortedMap()?.entries?.joinToString("\n") { (k,v) -> "$k = ${v ?: "NULL"}" }}",style=MaterialTheme.typography.bodySmall)
            Text("Thread: ${r.caller.thread}\nWorkflow: ${r.caller.workflow}\nVault: ${r.origin.vault}\nSession epoch: ${r.origin.epoch}\nGeneration: ${r.caller.generation}\nRevision: ${r.caller.revision}\nOperation: ${r.operation}\nExpires: ${Instant.ofEpochMilli(r.prepared+NativeCalendarPolicy.TTL)}\nDigest: ${probe.digest}",style=MaterialTheme.typography.bodySmall)
            Button(onClick={action { controller.approveCalendarSupport(state.id,probe.digest) }},enabled=active && state.checkpoint==WorkflowCheckpoint.EXACT_REVIEW) { Text("I created this disposable event — approve check once") }
            TextButton(onClick={action { controller.invalidateCalendarReview(state.id) }},enabled=active) { Text("Cancel support check — no dispatch") }
        }
        editor.review?.let { review ->
            HorizontalDivider(); Text("Exact one-use native review — ${if(review.original==null) "CREATE" else "UPDATE ${review.original.id}"}",style=MaterialTheme.typography.titleMedium)
            Text(review.fields.display())
            Text("Calendar: ${review.calendar.name} (ID ${review.calendar.id})\nAccount: ${review.calendar.account} (${review.calendar.accountType})")
            review.original?.let { Text("Reviewed original:\n${it.fields.display()}\nUnmodified fields preserved; concurrent changes refuse this update.") }
            Text("Thread: ${review.caller.thread}\nOperation: ${review.operation}\nExpires: ${Instant.ofEpochMilli(review.prepared+NativeCalendarPolicy.TTL)}\nDigest: ${review.digest}",style=MaterialTheme.typography.bodySmall)
            Text("Approve only these exact values once. No attendees/invitations. Existing reminders are preserved; device-calendar defaults may apply. Device-local save/readback only; Android may later sync the chosen account. Stop invalidates approval but cannot undo a dispatched write.")
            Button(onClick={action { controller.saveNativeCalendar(state.id,review.digest) }},enabled=active && state.checkpoint==WorkflowCheckpoint.EXACT_REVIEW) { Text("Approve/save this exact native event once") }
        }
        when(val result=editor.result) {
            is NativeCalendarResult.ProbeVerified -> {
                Text("Bounded support check passed for this exact provider/build. Original public snapshot verified after both tests. This is not a formal serializability or all-OEM guarantee. Receipt ${result.operationId}\nKnown event ${result.eventUri}")
                TextButton(onClick={action { controller.newCalendarRequestAfterCheck(state.id) }}) { Text("Start new calendar request — separate exact approval") }
            }
            is NativeCalendarResult.ProbeInspection -> {
                Text("Read-only probe inspection: exact original snapshot now matches = ${result.exactOriginal}. Retained matching provider receipt = ${result.qualifiedReceipt}. An unchanged record alone never proves rollback. No restored write approval.\nKnown event ${result.eventUri}")
                if(result.qualifiedReceipt) TextButton(onClick={action { controller.newCalendarRequestAfterCheck(state.id) }}) { Text("Start new calendar request — separate exact approval") }
            }
            is NativeCalendarResult.NativeRecordVerified -> Text("VerifiedSavedLocally\nOperation ${result.operationId}\nNative record ${result.eventUri}\nNot a cloud or invitation receipt.")
            is NativeCalendarResult.Uncertain -> Text("Uncertain operation ${result.operationId}\nKnown record: ${result.eventUri ?: "not persisted; manual inspection only"}")
            is NativeCalendarResult.PageHandoff -> Text("Page handoff only: ${result.detail} — NOT a verified record")
            null -> Unit
        }
    }
}
