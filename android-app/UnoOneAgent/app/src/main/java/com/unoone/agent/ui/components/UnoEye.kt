package com.unoone.agent.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import kotlin.random.Random

/**
 * The UnoOne living eye — the mobile port of the desktop identity (owner law,
 * 2026-11-24): the ORIGINAL "O inside O" is a VERTICALLY OVAL eyeball — never
 * circular. Locked geometry: sclera rx:ry = 1:1.22; the pupil is an OVAL
 * (ry = rx * 1.30) resting LEFT-of-center (cx - 0.18 * sclera_rx); a small
 * white highlight dot upper-left INSIDE the pupil; no outline ring. Do not
 * alter geometry, proportions, pupil, colors or visual identity.
 * The pupil dilates when the agent is working and blinks when idle — the same
 * animation behavior as the desktop UnoEye.
 */
@Composable
fun UnoEye(
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 72.dp,
    accent: Color = Color(0xFF8B5CF6),
    sclera: Color = Color(0xFFFAF6FF),
    working: Boolean = false,
    blinkEnabled: Boolean = true,
) {
    var blink by remember { mutableStateOf(false) }

    // Idle blink: every 2.2-4.0 s, a ~180 ms squash. Same cadence as the desktop eye.
    LaunchedEffect(blinkEnabled) {
        if (!blinkEnabled) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(2200L + Random.nextLong(0, 1800))
            blink = true
            kotlinx.coroutines.delay(90)
            blink = false
            kotlinx.coroutines.delay(90)
        }
    }

    Canvas(modifier = modifier.size(size)) {
        val sizePx = size.toPx()
        val dilation = if (working) 1.25f else 1f
        // NOTE: inside Canvas, DrawScope.size shadows the intended sizePx param.
        val scleraRx = sizePx * 0.36f
        val scleraRy = sizePx * 0.44f
        val cx = center.x
        val cy = center.y

        // Blink closes as an ellipse squash toward the center line.
        val ry = if (blink) scleraRy * 0.10f else scleraRy

        // Sclera — vertically oval, no ring.
        drawOval(
            color = sclera,
            topLeft = Offset(cx - scleraRx, cy - ry),
            size = Size(scleraRx * 2f, ry * 2f),
        )

        // Pupil — an OVAL resting left-of-center; dilates with mood.
        val pupilRx = scleraRx * 0.42f * dilation
        val pupilRy = pupilRx * 1.30f
        val pupilCx = cx - scleraRx * 0.18f
        val pupilCy = cy + scleraRy * 0.04f
        drawOval(
            color = accent,
            topLeft = Offset(pupilCx - pupilRx, pupilCy - pupilRy),
            size = Size(pupilRx * 2f, pupilRy * 2f),
        )
        // Highlight dot — upper-left inside the pupil.
        val hlR = pupilRx * 0.20f
        drawCircle(
            color = Color.White.copy(alpha = 0.9f),
            radius = hlR,
            center = Offset(pupilCx - pupilRx * 0.20f, pupilCy - pupilRy * 0.30f),
        )
    }
}
