package com.unoone.agent.ui.screens
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.unoone.agent.mail.MailPreview
import android.view.WindowManager.LayoutParams.FLAG_SECURE

@Composable internal fun MailPreviewCard() {
    val token=remember { Any() }
    val history by MailPreview.text.collectAsState()
    val context=LocalContext.current
    val window=(context as? android.app.Activity)?.window ?: return
    LifecycleResumeEffect(token) {
        MailPreview.attach(token)
        onPauseOrDispose { MailPreview.detach(token) }
    }
    if (history.isEmpty()) return
    DisposableEffect(window) {
        val wasSet=window.attributes.flags and FLAG_SECURE != 0
        window.addFlags(FLAG_SECURE)
        onDispose { if (!wasSet) window.clearFlags(FLAG_SECURE) }
    }
    LaunchedEffect(history) { kotlinx.coroutines.delay(90000); MailPreview.dismiss() }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("Private email preview",style=MaterialTheme.typography.titleMedium)
            TextButton(onClick=MailPreview::dismiss) { Text("Close preview") }
            key(history) { Text(history, Modifier.heightIn(max=300.dp).verticalScroll(rememberScrollState())) }
        }
    }
}
