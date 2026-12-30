package com.unoone.agent.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.unoone.agent.conversation.ConversationWorkflowController
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.organizer.OrganizerHandoffs
import com.unoone.agent.providers.*
import kotlinx.coroutines.*

private fun Context.hostActivity(): Activity? = when(this) { is Activity -> this; is ContextWrapper -> baseContext.hostActivity(); else -> null }

/** Provider-neutral status, not transport parity. Only Google has API connection controls. */
@Composable internal fun ConnectedAppsScreen(controller: ConversationWorkflowController, workflowId: String?, onBack: () -> Unit) {
    val context=LocalContext.current; val scope=rememberCoroutineScope(); val lifecycle=LocalLifecycleOwner.current.lifecycle
    val service=controller.provider
    var status by remember { mutableStateOf<ConnectedAppState?>(null) }
    var client by remember { mutableStateOf("") }; var writes by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }; var message by remember { mutableStateOf("") }
    var epoch by remember { mutableLongStateOf(0) }
    val nonce=remember(workflowId) { workflowId?.let { controller.states.value[it]?.connectionNonce } }
    val apps=remember { OrganizerHandoffs.mailApps(context) }
    fun returned() { if(workflowId!=null && nonce!=null) controller.connectionReturned(workflowId,nonce) }
    fun local(block: () -> Unit) {
        if(busy) return
        val ticket=runCatching { service.captureRequest() }.getOrElse { message="Enable/unlock UnoOne and retry explicitly."; return }
        val captured=epoch; busy=true
        scope.launch {
            try { withContext(Dispatchers.IO) { ticket.checkActive(); block(); ticket.checkActive() }; if(captured==epoch) status=service.connectedStatus() }
            catch(e: CancellationException) { throw e }
            catch(_:Exception) { if(captured==epoch) message="Unavailable/declined/locked. No connection or action inferred; review status and retry explicitly." }
            finally { ticket.close(); if(captured==epoch) busy=false }
        }
    }
    var authBusy by remember { mutableStateOf(false) }
    fun accept(attempt: ProviderService.OAuthAttempt, auth: com.google.android.gms.auth.api.identity.AuthorizationResult) {
        // No fresh request capture at callback time: only the original attempt authorizes IO.
        scope.launch {
            try { withContext(Dispatchers.IO) {
                // 2026-12-22 daily-lane audit item 5: one bounded live check right after
                // authorization turns "token present, not verified" into a real status —
                // success stores the verification, failure records the observed error.
                service.accept(attempt,auth)
                runCatching { service.read(attempt.ticket, "LABELS") }
            }; status=service.connectedStatus() }
            catch(e: CancellationException) { throw e }
            catch(_:Exception) { message="Invalid, stale or unavailable authorization; nothing inferred." }
            finally { authBusy=false; returned() }
        }
    }
    LaunchedEffect(Unit) { status=withContext(Dispatchers.IO) { service.connectedStatus() } }
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver { _,event -> if(event==Lifecycle.Event.ON_STOP) {
            service.stop(keepAuthorization=true); epoch++; busy=false; status=null; client=""
        } }
        lifecycle.addObserver(observer)
        onDispose { service.stop(); lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        TextButton(onClick={ returned(); onBack() }) { Text("Back to conversation") }
        Text("Connected apps",style=MaterialTheme.typography.headlineSmall)
        Text("Status inspection is local, not a network probe. Connecting never approves a read, save, send or booking. Return to the same task and press Continue.")
        status?.let { s ->
            Text("${s.name} · ${s.support}",style=MaterialTheme.typography.titleMedium)
            Text(s.authorizationLabel()); s.account?.let { Text("Account: $it") }
            Text("Actual granted scopes: ${s.scopes.sorted().joinToString().ifBlank { "none" }}")
            Text("Local token expiry bound: ${s.expiresMs?.let(java.time.Instant::ofEpochMilli) ?: "unknown"}")
            Text("Last successful bounded read: ${s.lastReadMs?.let(java.time.Instant::ofEpochMilli) ?: "none observed"} ${s.lastReadOperation}")
            Text("Send / save requires gmail.compose. Calendar writes require calendar.events. Missing compose: ${s.missing(setOf("https://www.googleapis.com/auth/gmail.compose")).isNotEmpty()}. Separate native exact review always required.")
        }
        Text("Google read connection requests the existing bundled Gmail readonly + Calendar readonly scopes. Independent narrower read authorization is not implemented. SDK availability/signer must be checked by actual authorization; not live-provider qualified.")
        TextButton(onClick={local { }},enabled=!busy) { Text("Refresh local status — no provider read") }
        OutlinedTextField(client,{com.unoone.agent.conversation.EditableTextPolicy.accept(it,{ value -> client=value },{ message=it })},label={Text("Registered Android OAuth client ID")},enabled=!busy)
        Text("Use this app's registered Android package and actual signer. No desktop/web client or pasted tokens.")
        Button(onClick={local { service.configure(client) }},enabled=!busy && status?.account==null && client.isNotBlank()) { Text("Save app configuration locally") }
        Row { Checkbox(writes,{writes=it},enabled=!busy); Text("Also request compose/modify/calendar-event scopes") }
        Text(service.consentPreview(writes),style=MaterialTheme.typography.bodySmall)
        Button(onClick={
            val activity=context.hostActivity()
            if(activity==null) message="Activity unavailable"
            else { authBusy=true; service.authorize(activity,writes,::accept,
                { message=it; authBusy=false; returned() }) }
        },enabled=!busy && !authBusy && status?.authorization !in listOf(null,"UNCONFIGURED","LOCKED_OR_UNAVAILABLE")) { Text("Authorize / reconnect with Google SDK") }
        if(authBusy) TextButton(onClick={ service.stop(); authBusy=false; message="Authorization cancelled; late returns cannot reconnect." }) { Text("Cancel authorization") }
        TextButton(onClick={local { service.disconnect { result -> scope.launch { message=result } } }},enabled=!busy && status?.account!=null) { Text("Disconnect / revoke Google") }
        Text("Protected reviews: 128 entries / 1 MiB maximum; at most 2048 minimal discarded-review ID/digest markers. Discard erases only never-attempted prepared draft payloads and invalidates their reviews. Uncertain and terminal receipts are retained; they never become retry permission.")
        TextButton(onClick={local { val count=service.discardUnattempted(); message="Discarded $count never-attempted reviews. Existing approvals invalid; prepare afresh." }},enabled=!busy && !authBusy) { Text("Discard all unattempted prepared reviews locally") }
        HorizontalDivider()
        listOf("Outlook" to "com.microsoft.office.outlook", "Zoho Mail" to "com.zoho.mail").forEach { (name,pkg) ->
            val app=apps.firstOrNull { it.packageName==pkg }; val s=ConnectedAppsPolicy.unsupported(name,app!=null)
            Text("$name · ${s.support}\n${s.authorization}")
            if(app!=null) TextButton(onClick={ message=runCatching { OrganizerHandoffs.openMail(context,app,GlobalTaskCancellation.generation) }.getOrDefault("Installed mail handoff unavailable; nothing sent") }) { Text("Open installed $name composer — handoff only") }
        }
        Text("Other installed mailto handlers (not API connections):")
        apps.filter { it.packageName !in setOf("com.microsoft.office.outlook","com.zoho.mail") }.forEach { app ->
            TextButton(onClick={message=runCatching { OrganizerHandoffs.openMail(context,app,GlobalTaskCancellation.generation) }.getOrDefault("Handoff unavailable; nothing sent")}) { Text("Open ${app.label} — handoff only") }
        }
        if(message.isNotBlank()) Text(message)
        val calendarGranted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val calendarWriteGranted = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED
        Text("Device calendar READ: ${if(calendarGranted) "GRANTED locally" else "NOT GRANTED"} · WRITE: ${if(calendarWriteGranted) "GRANTED locally" else "NOT GRANTED"}. These are OS grants, not write approval or successful read/save evidence.")
        Text("Native writes fail closed until you run the native “Check calendar write support” flow in a calendar task: manually create and select the disposable past event, review the exact bounded probe, then approve once. A successful native receipt is bound to the resolved provider package/component/version/signers and OS/app build; updates invalidate it. This is a bounded observed check, not an all-OEM transaction guarantee. Phone validation is pending until the check actually runs. Choose an actual writable calendar/account, exact times and a one-use native review. WRITE permission is requested only there on an explicit gesture. No Google/Graph login is needed; local record verification does not verify cloud sync or invitations.")
        Text("Device calendar: Android permission only; no calendar account/token is inferred. An explicit calendar request may read one stated day when Android permission is already granted; otherwise choose a day in the conversation. No access means availability unknown.")
    }
}
