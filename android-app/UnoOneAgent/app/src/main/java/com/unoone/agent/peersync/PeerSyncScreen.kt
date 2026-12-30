package com.unoone.agent.peersync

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString

/** No rememberSaveable/preferences; backgrounding clears prose and closes live sockets. */
@Composable fun PeerSyncScreen(onBack: () -> Unit) {
    val context = LocalContext.current; val service = remember { PeerSyncService(context) }; val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var view by remember { mutableStateOf<PeerSyncService.View?>(null) }
    var offer by remember { mutableStateOf("") }; var address by remember { mutableStateOf("") }
    var compared by remember { mutableStateOf(false) }; var persona by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(setOf<String>()) }; var separate by remember { mutableStateOf(false) }
    var unify by remember { mutableStateOf(false) }; var archive by remember { mutableStateOf(false) }; var sharedTasks by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }; var message by remember { mutableStateOf("") }
    var generation by remember { mutableLongStateOf(0) }; var confirmRevoke by remember { mutableStateOf(false) }
    fun clearReview() {
        view = null; offer = ""; address = ""; selected = emptySet(); compared = false
        separate = false; unify = false; archive = false; sharedTasks = false; persona = false; confirmRevoke = false
    }
    fun stopped() {
        generation++; clearReview()
        message = service.lastStopOutcome + ". Earlier exchanges may be saved on either device. Reopen details to check."
    }
    fun run(receipt: String, block: () -> PeerSyncService.View) {
        if (busy) return
        busy = true; message = "Working…"; val ticket = generation
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                if (ticket == generation) {
                    check(result.ticket == service.ticket() && com.unoone.agent.vaultbridge.VaultConnection.isBridgeAllowed())
                    view = result; message = result.receipt.ifEmpty { receipt }
                }
            } catch (e: Exception) {
                if (ticket == generation) {
                    clearReview()
                    message = (e as? PeerSyncService.Interrupted)?.progress
                        ?: "Could not verify this change. Unlock the phone, reopen details and check both identities and the selected board mode before trying again."
                }
            } finally { busy = false }
        }
    }
    fun sync(shown: PeerSyncService.View, limit: Int) {
        val target = address.trim()
        run("") { service.sync(shown, target, limit) }
    }
    DisposableEffect(service) {
        val registration = com.unoone.agent.core.runtime.GlobalTaskCancellation.register(service) { owner ->
            owner.stop()
            scope.launch { stopped() }
        }
        onDispose { registration.close() }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { service.stop(); stopped() } }
        lifecycle.addObserver(observer); onDispose { generation++; service.stop(); lifecycle.removeObserver(observer) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = { service.stop(); onBack() }) { Text("Back") }
        Text("Connect to UnoOne Power", style = MaterialTheme.typography.headlineSmall)
        Text("1. Open pairing on your computer. 2. Compare both identities. 3. Choose what to share and sync. This transfers selected profile and task records, not models or chats. Use a trusted local network. Connect to a private or loopback IPv4 address you type in, with strong device-to-device encryption. Nothing goes to the cloud, nothing is sent in the background, and the other device never gets permission to run anything on this phone. Wi-Fi Direct and automatic discovery are not supported.")
        Text("If you choose \"Same person\", both screens must belong to the same UnoOne identity — mismatched identities are refused. \"Keep separate for review\" keeps both sides' history untouched and merges nothing. Both screens must choose the same option. \"Unify\" starts a shared board: your older records move into a locked local archive (nothing is re-linked), and the shared name is chosen automatically — only after both screens approve. Encryption keys stay separate on each device.")
        Button(enabled = !busy, onClick = { clearReview(); val t = service.ticket(); run("Pairing details loaded on this phone. No transfer started.") { service.view(t) } }) { Text("Show my pairing details") }
        TextButton(onClick = { service.stop(); stopped() }) { Text("Stop session") }
        if (message.isNotEmpty()) Text(message)
        view?.let { v ->
            val s = v.state
            Text("Each device has a different code. Check that Power shows this phone’s full code:")
            OutlinedTextField(value = s.local.fingerprint, onValueChange = {}, readOnly = true, label = { Text("My safety code") }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = PeerProtocol.json.encodeToString(s.local), onValueChange = {}, readOnly = true, label = { Text("My pairing details (public, safe to share)") }, modifier = Modifier.fillMaxWidth())
            if (s.peer == null) {
                OutlinedTextField(enabled = !busy, value = offer, onValueChange = { if (it.length <= 2048) { offer = it; compared = false; archive = false; selected = emptySet(); sharedTasks = false; persona = false } }, label = { Text("Paste the pairing details shown on the computer (UnoOne Power)") }, modifier = Modifier.fillMaxWidth())
                val remote = remember(offer) { runCatching { PeerProtocol.parseOffer(offer) }.getOrNull() }
                if (remote != null) Text("Computer safety code: ${remote.fingerprint}")
                else if (offer.isNotBlank()) Text("Paste complete, valid pairing details.")
                Row { Checkbox(enabled = remote != null && !busy, checked = compared, onCheckedChange = { compared = it }); Text("I checked this code against the computer's own screen — not a message or short link.") }
                if (!unify) Row { Checkbox(enabled = !busy, checked = separate, onCheckedChange = { separate = it; compared = false }); Text(if (separate) "Keep separate for review (nothing adopted or overwritten)" else "Same person (mismatched identities are refused)") }
                Row { Checkbox(enabled = !busy, checked = unify, onCheckedChange = { unify = it; archive = false; compared = false; separate = false; selected = emptySet(); sharedTasks = false }); Text("Unify into one shared board (old local board archived)") }
                if (unify) {
                    Text("Starts a new shared board on both devices. Your old name and tasks stay encrypted in a permanent local archive on this phone — they are not re-linked, imported or sent, and cannot be rolled back from the app. Check your selections for private text first.")
                    Row { Checkbox(enabled = !busy, checked = archive, onCheckedChange = { archive = it }); Text("I approve moving my current board into the local archive and switching to the shared identity once both screens approve.") }
                    Row { Checkbox(enabled = !busy, checked = sharedTasks, onCheckedChange = { sharedTasks = it }); Text("Share all new tasks, drafts and notes, events, reminders and deletion records") }
                }
                Text("Choose what this phone is allowed to send. Selection is fixed after approval. New tasks are included only if you choose all new shared tasks. Check everything you select for private or unedited mail before approving.")
                Row { Checkbox(enabled = !busy, checked = persona, onCheckedChange = { persona = it }); Text("Share my profile name and remembered preferences") }
                if (!unify) v.local.tasks.forEach { t -> Row { Checkbox(enabled = !busy, checked = t.spec.task_id in selected, onCheckedChange = { checked -> selected = if (checked) selected + t.spec.task_id else selected - t.spec.task_id }); Text(t.spec.goal + " (draft, events and reminder history)") } }
                Button(enabled = !busy && compared && remote != null && (!unify || archive), onClick = {
                    val pasted = offer; val verified = compared; val archived = archive
                    val mode = if (unify) IdentityChoice.UNIFY_ARCHIVE else if (separate) IdentityChoice.KEEP_SEPARATE_REVIEW else IdentityChoice.SAME_PERSON
                    val ids = if (!unify) selected.toList() else if (sharedTasks) listOf("00000000-0000-0000-0000-000000000000") else emptyList()
                    val selection = PeerSelection(persona, ids)
                    run("Selection saved on this phone. No exchange yet.") {
                        service.approve(v, pasted, selection, mode, verified, archived)
                    }
                }) { Text("Save pairing and selection") }
            } else {
                Text("Peer safety code: ${s.peer.offer.fingerprint}")
                Text(if (s.peer.revoked) "REVOKED — this pairing is blocked from now on; copies the other device already received cannot be erased remotely." else "Approved on this phone. The computer must also approve it, then choose \"Listen for one page\" there.")
                Text("Saved incoming positions: ${v.counts.received} · Local positions acknowledged: ${v.counts.acknowledged} of ${v.counts.total} · Awaiting acknowledgement: ${v.counts.pending}")
                Text("Counts include withheld markers, not just shared content. Power’s remaining count is unknown. The next request reports this phone’s saved cursor. Offline only blocks all peer transfers.")
                if (s.peer.choice == IdentityChoice.UNIFY_ARCHIVE && !s.peer_confirmed) Text("No matching Power confirmation saved in the pairing record yet. Old local records are excluded from the queue.")
                OutlinedTextField(enabled = !busy, value = address, onValueChange = { if (it.length <= 80) address = it }, label = { Text("Computer's Wi-Fi address, e.g. 192.168.1.12:43123") }, modifier = Modifier.fillMaxWidth())
                val canSync = !busy && !s.peer.revoked && address.isNotBlank()
                Button(enabled = canSync, onClick = { sync(v, 1) }) { Text("Sync one page now") }
                Text("For a one-page listener, repeat Listen on Power then Sync one page here. Only use multiple pages if Power can accept successive connections at this address. Stops at the first failure or stalled cursor; no background retry.")
                OutlinedButton(enabled = canSync, onClick = { sync(v, PAGE_LIMIT) }) { Text("Try up to $PAGE_LIMIT pages") }
                TextButton(enabled = !busy && !s.peer.revoked, onClick = { confirmRevoke = true }) { Text("Revoke peer") }
                Text(if (s.peer.choice == IdentityChoice.UNIFY_ARCHIVE) "Shared board: reopen Personal agent to view and edit the merged view. Conflicts are kept aside for you to review. Anything received is view-only — it never runs on its own." else "REVIEW ONLY: history stays separate on each device. No reset or re-pairing.")
                s.personaReview()?.let { Text("Profile conflict to review: $it") }
                s.remoteTasks().forEach { t ->
                    Text(if (t.deleted) "Deleted task (deletion kept on record)" else t.goal, style = MaterialTheme.typography.titleMedium)
                    Text("${t.status} · view only — never runs by itself")
                    if (!t.deleted) { Text(t.draft); t.events.forEach { e -> Text("${e.transition} · step ${e.step} · log ${e.evidence_ref ?: "none"}") }; t.snooze?.let { Text("Manual reminder: ${java.time.Instant.ofEpochMilli(it)}") } }
                }
            }
            Text("Limits: at most 8 changes per page, 256 KiB per send, 2,048 stored operations and 4 MiB of encrypted review state — nothing is dropped to stay under these limits. Deletion removes items from view but is not secure erasure. Chats, provider accounts, models and skills are never synced.")
        }
    }
    val reviewed = view
    if (confirmRevoke && reviewed != null) AlertDialog(onDismissRequest = { confirmRevoke = false }, title = { Text("Revoke this peer?") }, text = { Text("This stops all future syncing. Copies the other device already received stay on that device. There is no reset or re-pairing.") }, confirmButton = { TextButton(onClick = { confirmRevoke = false; run("Pairing revoked on this phone. Copies already shared remain on the computer.") { service.revoke(reviewed) } }) { Text("Revoke") } }, dismissButton = { TextButton(onClick = { confirmRevoke = false }) { Text("Keep peer") } })
}
