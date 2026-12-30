package com.unoone.agent.ui.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.unoone.agent.document.DocumentOutputAction
import com.unoone.agent.ui.viewmodel.AgentViewModel

@Composable
internal fun DocumentSummaryCard(viewModel: AgentViewModel) {
    val document by viewModel.loadedDocument.collectAsState()
    val busy by viewModel.isLoadingDocument.collectAsState()
    val outputBusy by viewModel.documentOutputBusy.collectAsState()
    val summary by viewModel.documentSummary.collectAsState()
    val status by viewModel.documentStatus.collectAsState()
    val enabled by viewModel.isAgentEnabled.collectAsState()
    if (document == null && !busy && status.isBlank()) return
    Card(Modifier.fillMaxWidth().padding(12.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Selected document · on-device only", style = MaterialTheme.typography.titleSmall)
            document?.let {
                Text("${it.name.take(200)} · ${it.kind} · ${it.text.length} extracted characters" +
                    if (it.pagesOrSheets > 0) " · ${it.pagesOrSheets} pages/sheets reported" else "")
                if (it.truncated) Text("Partial source: extraction reached a size/page limit.", color = MaterialTheme.colorScheme.error)
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(status, style = MaterialTheme.typography.bodySmall)
            summary?.let {
                Text(it.notice, style = MaterialTheme.typography.labelSmall)
                Text(it.text, style = MaterialTheme.typography.bodyMedium)
                TextButton(enabled = enabled, onClick = { viewModel.readReplyAloud(speechChunks(it.notice + " " + it.text)) }) { Text("Read summary aloud") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(enabled = enabled && !busy && !outputBusy,
                        onClick = { viewModel.reviewDocumentOutput(DocumentOutputAction.SAVE_NOTE) }) { Text("Review save note") }
                    TextButton(enabled = enabled && !busy && !outputBusy,
                        onClick = { viewModel.reviewDocumentOutput(DocumentOutputAction.SHARE) }) { Text("Review share") }
                }
            }
            Row {
                TextButton(enabled = enabled && document != null && !busy && !outputBusy,
                    onClick = { viewModel.askAboutDocument("") }) { Text("Summarize on this phone") }
                TextButton(enabled = !outputBusy, onClick = viewModel::clearDocument) { Text("Clear attachment") }
            }
        }
    }
}

@Composable
internal fun DocumentOutputReviewDialog(viewModel: AgentViewModel) {
    val review by viewModel.documentReview.collectAsState()
    val context = LocalContext.current
    val item = review ?: return
    AlertDialog(onDismissRequest = viewModel::dismissDocumentReview,
        title = { Text(if (item.action == DocumentOutputAction.SAVE_NOTE) "Save this exact summary?" else "Share this exact summary?") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text(if (item.action == DocumentOutputAction.SAVE_NOTE)
                    "Creates a note in the existing encrypted local Notes store, with its normal vault mirroring. No command in this text is executed."
                    else "This opens Android's share sheet. The app you choose may send this text off-device. Nothing is shared automatically.")
                Spacer(Modifier.height(12.dp))
                Text(item.summary.noteBody())
            }
        },
        confirmButton = { TextButton(onClick = { viewModel.confirmDocumentOutput(context, item) }) {
            Text(if (item.action == DocumentOutputAction.SAVE_NOTE) "Save note" else "Open share sheet")
        } },
        dismissButton = { TextButton(onClick = viewModel::dismissDocumentReview) { Text("Cancel") } })
}
