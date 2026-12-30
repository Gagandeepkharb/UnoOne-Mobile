package com.unoone.agent.voice

/** One loop-local command grant. Neither a failed decode nor a restart can extend it. */
internal class WakeCommandWindow {
    enum class Decision { WAIT, NO_SPEECH, DECODE, LIMIT }
    val audio = PcmChunkAccumulator()
    private val segments = StringBuilder()
    // Allow two ordinary rolls, but never renew the grant just because STT returned text.
    private var remainingBytes = MAX_GRANT_BYTES
    private var quietBytes = 0
    private var started = false
    private var segmentSpeech = false
    fun startNextSegment() { segmentSpeech = false }
    fun silentTail() = rolling && !segmentSpeech
    var active = false
        private set
    var includesWake = false
        private set
    val rolling get() = segments.isNotEmpty()

    fun reset() {
        segmentSpeech = false
        active = false
        includesWake = false
        started = false
        remainingBytes = MAX_GRANT_BYTES
        quietBytes = 0
        segments.clear()
        audio.clear()
    }

    fun begin(withWake: Boolean = false, prefixBytes: Int = 0) {
        reset()
        require(prefixBytes in 0 until PcmChunkAccumulator.DEFAULT_MAX_BYTES)
        remainingBytes -= prefixBytes
        active = true
        includesWake = withWake
        started = withWake // KWS already retained a burst; still require transcript verification.
    }

    // A 100 ms poll otherwise rounds the 850 ms endpoint up to 900 ms even on ideal reads.
    // Schedule closer to the endpoint, but let only observed PCM prove silence.
    fun nextPollMs(): Long {
        if (!started || quietBytes == 0) return 100L
        val left = VoiceActivityPolicy.TRAILING_SILENCE_MS * 32 - quietBytes
        return ((left + 31) / 32).coerceIn(20L, 100L)
    }

    // Count actual mono PCM16, not polls: short AudioRecord reads are not full intervals.
    fun observe(bytes: Int, speech: Boolean): Decision {
        check(active)
        require(bytes >= 0)
        if (bytes > remainingBytes) return expire()
        remainingBytes -= bytes
        if (speech) { started = true; segmentSpeech = true }
        quietBytes = if (speech) 0 else quietBytes + bytes
        return when {
            !started && quietBytes >= UtteranceCompletionPolicy.ONSET_MS * 32 -> {
                reset()
                Decision.NO_SPEECH
            }
            started && quietBytes >= VoiceActivityPolicy.TRAILING_SILENCE_MS * 32 -> Decision.DECODE
            remainingBytes == 0 -> expire()
            else -> Decision.WAIT
        }
    }

    private fun expire(): Decision {
        // Leave only the current PCM for the service's independent exact Stop check.
        active = false
        includesWake = false
        segments.clear()
        return Decision.LIMIT
    }

    fun retain(text: String) {
        check(active)
        if (text.isBlank()) return
        if (rolling) segments.append(' ')
        segments.append(text.trim())
    }

    fun finish(tail: String): String {
        if (!active) return ""
        retain(tail)
        val text = segments.toString()
        reset()
        return text
    }

    companion object {
        const val MAX_GRANT_BYTES = 3 * PcmChunkAccumulator.DEFAULT_MAX_BYTES
    }
}
