package com.unoone.agent.voice

/**
 * What the always-on voice notification may say (owner report 2026-11-15: "it says Listening
 * but spoken commands never work"). The notification used to read "Listening locally" from
 * the moment the service started — before any speech engine existed, and forever when no
 * offline voice model was installed (the wake loop then sat in a silent wait-poll with the
 * indicator alive and capture dead). Law: "Listening" may never be shown when nothing can hear.
 *
 * Pure and JVM-tested. [text] is the single source of the notification wording.
 */
object WakeLaneTruth {
    const val LISTENING = "Listening locally — Mic active. Say 'UnoOne' or 'Listen' to give a command."
    const val STARTING = "Starting voice — not listening yet."
    const val NO_ENGINE = "Not listening: no offline voice model is ready on this phone (not installed, or it did not load). " +
        "Tap to open UnoOne, then Settings ▸ On-device Languages to set up voice."
    const val NO_MIC = "Not listening: microphone permission is off. Tap to open UnoOne and allow it."

    const val STOPPED = "Not listening: UnoOne's voice lane stopped after a problem. Open UnoOne to start it again."

    const val TITLE_LISTENING = "UnoOne listening locally"
    const val TITLE_NOT_LISTENING = "UnoOne voice is not listening"
    /** Paused, busy or any other text: neither claim. */
    const val TITLE_NEUTRAL = "UnoOne voice"

    /** Route the tap opens when voice cannot listen (matches the app's navigation route ids). */
    const val SETUP_ROUTE = "language_packs"

    /**
     * How long the wake lane may wait for an engine before it says so. Engines initialise
     * asynchronously after the service starts; a short grace avoids flashing "not installed"
     * during a normal start.
     */
    const val ENGINE_GRACE_MS = 8_000L

    enum class State { STARTING, LISTENING, NO_ENGINE, NO_MIC }

    /**
     * @param micPermission RECORD_AUDIO is granted
     * @param keywordSpotterReady the wake-word engine holds a loaded model
     * @param speechRecognizerReady the shared offline recognizer can decode the command
     * @param waitedMs how long the wake lane has been waiting for an engine
     */
    fun state(micPermission: Boolean, keywordSpotterReady: Boolean, speechRecognizerReady: Boolean, waitedMs: Long): State = when {
        !micPermission -> State.NO_MIC
        keywordSpotterReady && speechRecognizerReady -> State.LISTENING
        waitedMs >= ENGINE_GRACE_MS -> State.NO_ENGINE
        else -> State.STARTING
    }

    fun text(state: State): String = when (state) {
        State.STARTING -> STARTING
        State.LISTENING -> LISTENING
        State.NO_ENGINE -> NO_ENGINE
        State.NO_MIC -> NO_MIC
    }

    /**
     * The title follows the text. "Listening" is a WHITELIST: only texts that mean the mic is
     * really hearing get it. The three not-listening texts say so; anything else (paused for a
     * call, busy, an error) gets a neutral title — never "listening" by default.
     */
    fun title(text: String): String = when {
        text in HEARING -> TITLE_LISTENING
        text == STARTING || text == NO_ENGINE || text == NO_MIC || text == STOPPED -> TITLE_NOT_LISTENING
        else -> TITLE_NEUTRAL
    }

    /** The exact texts the service shows while the microphone is really capturing. Nothing else gets the listening title. */
    val HEARING = setOf(LISTENING, "Wake detected — capturing command...", "Listening for command...", "UnoOne is listening")

    /** What to show when the wake lane resumes (after a call, or after mic permission returns). */
    fun resumeText(micPermission: Boolean, recording: Boolean, engineReady: Boolean = true): String = when {
        !micPermission -> NO_MIC
        !engineReady -> NO_ENGINE
        recording -> LISTENING
        else -> STARTING
    }

    fun needsSetupTap(text: String): Boolean = text == NO_ENGINE || text == NO_MIC
}
