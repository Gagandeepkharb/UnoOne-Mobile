package com.unoone.agent.ui.screens

import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.phonecontrol.OcrControl
import com.unoone.agent.voice.VoiceModule
import kotlinx.coroutines.*

internal fun cameraReading(value: String?):String {
    val line=value?.replace(Regex("[\\p{Cf}\\p{Cc}\\s]+")," ")?.trim().orEmpty()
    return when {
        line.isEmpty() -> "No clear text. Hold steady, add light and try again."
        line.startsWith("Sensitive screen content withheld") || com.unoone.agent.core.device.SensitiveReadRedaction.hasSecretLabel(line) ||
            com.unoone.agent.life.LivingMemory.isSecret(line) -> "This may contain private details. Text withheld."
        else -> "Snapshot, possible text: “${line.take(360)}”" + if (line.length>360) " Only the beginning is shown." else ""
    }
}

/** Explicit still-image read. Not on the analyzer executor. No persistence, command dispatch or OCR logs. */
@Composable internal fun CameraReadButton(modifier:Modifier, voice:VoiceModule, view:()->PreviewView?, active:()->Boolean) {
    val context=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var epoch by remember { mutableLongStateOf(0L) }
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        resumed=true
        onPauseOrDispose { resumed=false; epoch++; message="" }
    }
    LaunchedEffect(message) { if (message.isNotBlank()) { delay(12000); message="" } }
    Column(modifier) {
        Button(enabled=resumed && !busy,onClick={
            if (!active() || busy || !resumed) return@Button
            val ticket=++epoch; val generation=GlobalTaskCancellation.generation
            busy=true;message="Reading one frame…"
            scope.launch {
                try {
                    val still=try { view()?.takeIf { it.previewStreamState.value==PreviewView.StreamState.STREAMING }?.bitmap }
                        catch (_:Exception) { null } catch (_:OutOfMemoryError) { null }
                    val answer=if(still==null) "Camera image unavailable. Try again." else try {
                        withContext(Dispatchers.Default) {
                            val reader=OcrControl(context)
                            try {
                                val result=reader.recognizeText(still)
                                if(result is Result.Success) cameraReading(result.data) else "I couldn't read this image."
                            } finally { reader.release() }
                        }
                    } catch (e:CancellationException) { throw e }
                    catch (_:Exception) { "I couldn't read this image." }
                    finally { still.recycle() }
                    if(ticket!=epoch || !resumed || !active() || generation!=GlobalTaskCancellation.generation) return@launch
                    message=answer
                    val talkback=(context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isTouchExplorationEnabled==true
                    if(!talkback && !voice.isSpeechBusy()) voice.speakAwait(answer)
                } finally { busy=false; if (message=="Reading one frame…") message="" }
            }
        }) { Text(if(busy) "Reading…" else "Read text here") }
        if(message.isNotEmpty()) Surface(color=Color.Black.copy(alpha=.88f),contentColor=Color.White) {
            Text(message,modifier=Modifier.padding(10.dp).semantics { liveRegion=LiveRegionMode.Polite },maxLines=5)
        }
    }
}
