package com.unoone.agent.voice

/** A final STT result is not evidence that the speaker finished the utterance. */
object UtteranceCompletionPolicy {
    enum class TerminalReason { SILENCE, MANUAL_DONE, DURATION_CUTOFF, CANCELLED }
    const val SHORTER_CUE = "That recording reached its limit. Please say a shorter command."
    const val UNCLEAR = "I didn't catch that. Tap the microphone to try again."
    const val ONSET_MS = 4_000L

    /** Second check after a native hit. Fuzzy STT aliases cannot start a command. */
    fun confirmWake(text: String): WakePhraseMatch? =
        WakePhraseMatcher.match(text)?.takeIf { it.confidence >= 0.9f }

    fun reliable(text: String?, confidence: Float): Boolean =
        !text.isNullOrBlank() && confidence in 0.6f..1f &&
            com.unoone.agent.voice.stt.TranscriptQuality.score(text, 0) >= 0.6f

    fun endpointReason(completed: Boolean): TerminalReason =
        if (completed) TerminalReason.SILENCE else TerminalReason.DURATION_CUTOFF

    /**
     * 2026-12-12 owner (live defect: "recording reached its limit" while the engine had already
     * DECODED the sentence): a duration-cutoff transcript is still text the STT finished on —
     * discarding it turned long commands into failures. Any terminal reason with a decoded,
     * non-blank transcript is eligible; the cue only matters when the cutoff ended with nothing.
     */
    fun eligible(reason: TerminalReason, transcript: String?): Boolean =
        !transcript.isNullOrBlank() && reason != TerminalReason.CANCELLED
}
