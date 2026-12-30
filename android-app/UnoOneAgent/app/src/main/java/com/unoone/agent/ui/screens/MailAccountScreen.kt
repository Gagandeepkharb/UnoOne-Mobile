package com.unoone.agent.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.unoone.agent.mail.MailDesk
import com.unoone.agent.mail.MailProviders

/**
 * One mail account: the address and a password, typed here and nowhere else. "Connect" signs in
 * once; only a sign-in that worked is saved. The password field is never pre-filled and its
 * contents are not kept across a screen rotation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MailAccountScreen(desk: MailDesk, onBack: () -> Unit) {
    // The password is on this screen: keep it out of screenshots and the recent-apps picture.
    val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
    androidx.compose.runtime.DisposableEffect(Unit) {
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE) }
    }
    val status by desk.state.collectAsState()
    // A saved account whose password this phone can no longer unlock (data moved from another phone) is not "connected".
    var accounts by remember { mutableStateOf(desk.accounts()) }
    var address by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var server by rememberSaveable { mutableStateOf("") }
    androidx.compose.runtime.LaunchedEffect(status) {
        if (!status.busy) {
            accounts = desk.accounts()
            // Typed again only after a failure; once connected the fields are emptied.
            if (status.message.startsWith("Connected")) { password = ""; address = ""; server = "" }
        }
    }
    val busy = status.busy
    val message = status.message
    val known = MailProviders.forAddress(address)
    val needsServer = MailProviders.isAddress(address) && known == null

    val composer: DraftOwner = androidx.lifecycle.viewmodel.compose.viewModel()
    val currentDraft = composer.current
    if (currentDraft != null) {
        MailComposeScreen(initial = currentDraft, source = composer.source, onEdit = composer::edit, onClose = composer::discard)
        return
    }

    Scaffold(topBar = {
        TopAppBar(title = { Text("Mail accounts") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        })
    }) { inner ->
        Column(Modifier.padding(inner).padding(horizontal = 18.dp).fillMaxSize().verticalScroll(rememberScrollState())) {
            Button(onClick = { password = ""; composer.open() }) { Text("Compose email") }
            Text("Review and send in your email app. No inbox connection required.",
                style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(16.dp))
            if (accounts.isNotEmpty()) {
                Text(if (accounts.size == 1) "Connected" else "Connected (${accounts.size})", style = MaterialTheme.typography.titleMedium)
                accounts.forEach { current ->
                    val ok = remember(current.address, status) { desk.usable(current.address) }
                    Text(current.address + (if (ok) "" else " — the saved password can no longer be unlocked on this phone; connect it again"),
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(top = 8.dp))
                    Text("Server: ${current.host}", style = MaterialTheme.typography.bodySmall)
                    androidx.compose.runtime.key(current) {
                        ReplyPicker(desk, current, ok && !busy) { draft ->
                            password = ""; composer.open(draft, current.address)
                        }
                    }
                    OutlinedButton(onClick = {
                        desk.disconnect(current.address); accounts = desk.accounts()
                        desk.say("Removed ${current.address} from this phone. Nothing changed at your mail service.")
                    }) { Text("Remove") }
                }
                Text("Inbox access is read-only. Say “summarize my latest email” or “list attachments on my latest email”. Individual messages appear briefly on Home, not chat history. You press Send in your email app.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 10.dp))
                Text("Say \"check my mail\" or \"any mail from Rahul\": every connected address is read and answered under its own name. For a daily check say \"every morning at 8 am check my mail\", then \"save it\".",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(20.dp))
                Text(if (accounts.size >= MailDesk.MAX_ACCOUNTS) "${MailDesk.MAX_ACCOUNTS} addresses is the limit. Remove one to add another." else "Add another address",
                    style = MaterialTheme.typography.titleSmall)
            } else {
                Text("Connect your email so UnoOne can tell you what has arrived. You can connect several addresses.", style = MaterialTheme.typography.bodyLarge)
                Text("The phone talks straight to each mail service. Passwords are stored encrypted on this phone only.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = address, onValueChange = { address = it.trim() }, label = { Text("Email address") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), modifier = Modifier.fillMaxWidth())
            if (known != null) Text(known.note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            if (needsServer) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = server, onValueChange = { server = it.trim() }, label = { Text("Mail server (IMAP), e.g. mail.example.com") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                Text("I do not know the server for this address. Your mail provider or office lists it as the \"IMAP server\".",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Password or app password") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            val chosen = known ?: MailProviders.custom(server)
            Button(enabled = !busy && MailProviders.isAddress(address) && password.isNotBlank() && chosen != null && chosen.works, onClick = {
                desk.connectFromScreen(address, password, chosen!!)
            }) { Text(if (busy) "Signing in…" else "Connect and test") }
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
            Spacer(Modifier.height(24.dp))
        }
    }
}
