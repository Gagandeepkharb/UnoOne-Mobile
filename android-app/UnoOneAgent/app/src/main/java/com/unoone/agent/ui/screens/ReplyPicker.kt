package com.unoone.agent.ui.screens
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.unoone.agent.mail.*
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import kotlinx.coroutines.launch

internal fun replySuggestion(item: MailItem): MailDraft? {
    val subject=MailAsk.safeSubject(item.subject).trim()
    val draft=MailDraft(to=item.fromAddress, subject=if (subject.startsWith("Re:",true)) subject else "Re: $subject")
    return draft.takeIf { it.copy(body="Check").error()==null }
}
@Composable internal fun ReplyPicker(desk:MailDesk, account:MailDesk.Account, enabled:Boolean, choose:(MailDraft)->Unit) {
    val scope=rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<MailItem>?>(null) }
    var working by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var ticket by remember { mutableLongStateOf(0) }
    var generation by remember { mutableLongStateOf(-1L) }
    LifecycleResumeEffect(account) { onPauseOrDispose { ticket++; rows=null; working=false } }
    OutlinedButton(enabled=enabled && !working, onClick={
        if(rows!=null){rows=null;return@OutlinedButton}
        failed=false; working=true; val id=++ticket;generation=GlobalTaskCancellation.generation
        scope.launch {
            val result=try { desk.recentForReview(account) } catch(e:kotlinx.coroutines.CancellationException){throw e} catch(_:Exception){null}
            if(ticket==id){ working=false; rows=if(generation==GlobalTaskCancellation.generation) result else null; failed=rows==null }
        }
    }) { Text(if(working) "Checking inbox…" else if(rows==null) "Reply to recent mail" else "Hide recent mail") }
    if(failed) Text("I couldn't read this inbox. Check connectivity, offline mode and sign-in.")
    rows?.let { items ->
        Text(if(items.isEmpty()) "No messages returned for the last 14 days." else "Up to five recent messages. Verify the From address before replying.")
        items.forEach { item ->
            val draft=replySuggestion(item)
            TextButton(enabled=enabled && draft!=null,onClick={
                if(draft!=null && generation==GlobalTaskCancellation.generation && account in desk.accounts()) choose(draft)
                else { rows=null; failed=true }
            }) { Text("${item.fromAddress.ifBlank { "Address unavailable" }} · ${MailAsk.safeSubject(item.subject).take(90)}") }
        }
    }
}
