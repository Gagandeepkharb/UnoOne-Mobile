package com.unoone.agent.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.unoone.agent.core.model.TimelineStep

/** Light text-for-speech cleanup: only markers the TTS voice would read verbatim (code fences,
 * ticks, bullet/heading markers, bold-italic emphasis) are stripped — actual words are kept.
 * Math/other single asterisks in prose survive intentionally. */
internal fun spokenText(raw: String): String = raw
    .replace(Regex("```[a-zA-Z]*[\\t ]*\\r?\\n"), " ")
    .replace("```", " ")
    .replace("`", "")
    .replace(Regex("^[\\s]*[-•>][\\s]+", RegexOption.MULTILINE), " ")
    .replace(Regex("^[\\s]*#{1,6}[\\s]+", RegexOption.MULTILINE), " ")
    .replace(Regex("[*]{2,3}"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

/**
 * Assistant-turn rich text — Power-innovation port: the desktop renders assistant markdown with
 * React elements only and never injects HTML; the Android analogue renders with AnnotatedString
 * only (no WebView, no HTML parsing anywhere). Supported: #..###### headings, **bold**, inline
 * `code`, fenced code blocks, "- "/bullet lines. Anything unsupported stays plain literal text.
 */
internal fun assistantMarkdown(content: String): AnnotatedString = buildAnnotatedString {
    val mono = SpanStyle(fontFamily = FontFamily.Monospace)
    val bold = SpanStyle(fontWeight = FontWeight.Bold)
    val heading = SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp)
    val lines = content.split('\n')
    var inFence = false
    lines.forEachIndexed { i, line ->
        if (i > 0) append('\n')
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            inFence = !inFence
            return@forEachIndexed
        }
        if (inFence) {
            withStyle(mono) { append(line) }
            return@forEachIndexed
        }
        val isHeading = Regex("^#{1,6}\\s+").containsMatchIn(trimmed) && trimmed.length > 1
        val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("• ")
        when {
            isHeading -> withStyle(heading) {
                appendInline(trimmed.dropWhile { it == '#' }.trimStart(), mono, bold)
            }
            isBullet -> { append("• "); appendInline(trimmed.removePrefix("- ").removePrefix("• "), mono, bold) }
            else -> appendInline(line, mono, bold)
        }
    }
}

/** Appends one line, splitting single-` and **code/bold** spans into styled runs. */
private fun AnnotatedString.Builder.appendInline(line: String, mono: SpanStyle, bold: SpanStyle) {
    var i = 0
    while (i < line.length) {
        when {
            line[i] == '`' -> {
                val end = line.indexOf('`', i + 1)
                if (end == -1) { append(line.substring(i)); return }
                withStyle(mono) { append(line.substring(i + 1, end)) }
                i = end + 1
            }
            i + 1 < line.length && line[i] == '*' && line[i + 1] == '*' -> {
                val end = line.indexOf("**", i + 2)
                if (end == -1) { append(line.substring(i)); return }
                withStyle(bold) { append(line.substring(i + 2, end)) }
                i = end + 2
            }
            else -> {
                val nextCode = line.indexOf('`', i)
                val nextBold = line.indexOf("**", i)
                val next = listOf(nextCode, nextBold).filter { it > -1 } + line.length
                append(line.substring(i, next.min()))
                i = next.min()
            }
        }
    }
}

/** One settled conversation turn (from the on-device turn store), ChatGPT-style bubble. */
@Composable
fun TurnBubble(
    role: String,
    content: String,
    modifier: Modifier = Modifier,
    // Read-aloud agent (owner round 2026-10-18): when set, the reply carries a speaker
    // affordance. Null on user turns — only the agent's replies are read aloud.
    onSpeak: (() -> Unit)? = null,
) {
    val isUser = role == "user"
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    color = if (isUser) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(16.dp),
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics {
                    contentDescription = if (isUser) "You said: $content" else "UnoOne replies: $content"
                    // New replies are announced to TalkBack without interrupting speech.
                    if (!isUser) liveRegion = LiveRegionMode.Polite
                },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (isUser) AnnotatedString(content) else assistantMarkdown(content),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (onSpeak != null) {
                    // Icon carries no description: the semantics live on the button modifier,
                    // which is what TalkBack focuses (same contract as the toolbar icon above).
                    IconButton(
                        onClick = onSpeak,
                        modifier = Modifier.semantics { contentDescription = "Read reply aloud" },
                    ) {
                        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null)
                    }
                }
            }
        }
    }
}

/**
 * The one live bubble: while the agent is working, its current step renders in the thread
 * (same presentation contract as the timeline cards, but bounded to a single bubble).
 */
@Composable
fun LiveStatusBubble(steps: List<TimelineStep>, modifier: Modifier = Modifier) {
    val latest = steps.lastOrNull() { it.status != com.unoone.agent.core.model.AgentStatus.DONE && it.detail.isNotBlank() }
        ?: steps.lastOrNull()
        ?: return
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .background(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(16.dp),
                )
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .semantics {
                    contentDescription = "Working: ${latest.label} ${latest.detail}"
                    liveRegion = LiveRegionMode.Polite
                },
        ) {
            Column {
                Text(
                    text = latest.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = latest.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

/** Quick-action suggestion chips (same labels/handling as the orchestrator's quick-action lane). */
@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun SuggestionChips(labels: List<String>, enabled: Boolean, onChip: (String) -> Unit) {
    if (labels.isEmpty()) return
    // 2026-11-14 owner cleanup: a flat Row pushed its tail chips off-screen (the "Create Note"
    // chip rendered at zero size past the display edge). FlowRow wraps them instead; every chip
    // stays tappable and nothing is silently discarded.
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEach { label ->
            androidx.compose.material3.SuggestionChip(
                onClick = { onChip(label) },
                enabled = enabled,
                label = { Text(label, style = MaterialTheme.typography.labelMedium) },
                modifier = Modifier.semantics { contentDescription = "Quick action: $label" },
            )
        }
    }
}