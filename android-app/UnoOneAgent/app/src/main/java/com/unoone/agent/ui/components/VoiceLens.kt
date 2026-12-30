package com.unoone.agent.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One large target: the eye, label and mic all invoke the same voice session. */
@Composable
internal fun VoiceLens(
    mood: UnoEyeMood, action: String, listening: Boolean, handsFree: Boolean,
    working: Boolean, compact: Boolean, agentEnabled: Boolean, onClick: () -> Unit
) {
    val interrupt = listening || handsFree || working
    val accent = if (interrupt) Color(0xFFFFD6B8) else Color(0xFF91F6DE)
    val state = when {
        !agentEnabled -> "Voice is off"
        listening -> "Listening…"
        handsFree -> "Getting ready to listen"
        working -> "Working…"
        mood == UnoEyeMood.SPEAKING -> "Speaking…"
        else -> "Tap to say one command"
    }
    val title = if (agentEnabled) action else "Enable UnoOne"
    Surface(onClick = onClick, shape = RoundedCornerShape(28.dp),
        color = Color(0xFF211D58), contentColor = Color.White,
        modifier = Modifier.fillMaxWidth().semantics {
            role = Role.Button
            liveRegion = LiveRegionMode.Polite
        }) {
        BoxWithConstraints(Modifier.background(Brush.horizontalGradient(listOf(
            Color(0xFF211D58), Color(0xFF413097), Color(0xFF5140B4))))) {
            val stack = maxWidth.value < 152 + 124 * LocalDensity.current.fontScale
            val eye = if (compact || stack) 56.dp else 76.dp
            Canvas(Modifier.matchParentSize()) {
                val origin = Offset(12.dp.toPx() + eye.toPx() / 2,
                    if (stack) 12.dp.toPx() + eye.toPx() / 2 else size.height / 2)
                repeat(8) { i ->
                    drawCircle(accent.copy(alpha = 0.27f - i * 0.033f),
                        radius = eye.toPx() * (0.43f + 0.09f * i), center = origin,
                        style = Stroke(width = 1.dp.toPx()))
                }
            }
            val copy: @Composable () -> Unit = {
                Column {
                    Text(title, style = MaterialTheme.typography.titleLarge,
                        fontSize = if (compact) 18.sp else 20.sp,
                        fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp)
                    Text(state, color = Color(0xFFEDEBFF), style = MaterialTheme.typography.bodySmall)
                }
            }
            Column(Modifier.padding(start = 12.dp, end = 16.dp, top = if (stack) 12.dp else 10.dp, bottom = 10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    UnoEyeAgentStateView(mood, Modifier.size(eye), accent, Color.White)
                    Box(Modifier.weight(1f)) { if (!stack) copy() }
                    Box(Modifier.size(if (compact) 48.dp else 54.dp).background(accent, CircleShape),
                        contentAlignment = Alignment.Center) {
                        Icon(if (interrupt) Icons.Default.Stop else Icons.Default.Mic, null,
                            modifier = Modifier.size(30.dp), tint = Color(0xFF17153A))
                    }
                }
                if (stack) Box(Modifier.padding(start = 6.dp, top = 6.dp)) { copy() }
            }
        }
    }
}
