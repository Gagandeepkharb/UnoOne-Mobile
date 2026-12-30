package com.unoone.agent.ui.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** One generation covers the entire reply, including pauses between chunks. */
internal class ReplyReadController(private val stopAudio: () -> Unit, private val onReading: (Boolean) -> Unit) {
    private val lock = Any()
    private var generation = 0L
    private var job: Job? = null
    fun stop() = synchronized(lock) {
        generation++
        val active = job
        job = null
        if (active != null) {
            active.cancel()
            stopAudio()
        }
        onReading(false)
    }
    fun start(scope: CoroutineScope, chunks: List<String>, allowed: () -> Boolean, speak: suspend (String) -> Boolean) {
        synchronized(lock) {
            stop()
            if (!allowed() || chunks.isEmpty()) return
            val ticket = generation
            onReading(true)
            val next = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    // The voice engine owns sentence splitting, its playback lock and the
                    // microphone echo guard. Keep that ownership for the complete reply.
                    val playback = synchronized(lock) {
                        if (ticket != generation || !allowed()) return@launch
                        async(start = CoroutineStart.UNDISPATCHED) { speak(chunks.joinToString(" ")) }
                    }
                    playback.await()
                } finally { synchronized(lock) { if (ticket == generation) { job = null; onReading(false) } } }
            }
            job = next
            if (!next.start()) {
                job = null
                onReading(false)
            }
        }
    }
}
