package com.unoone.agent.voice

/** Language transitions alone pause passive Stop recognition. Physical Stop remains available.
 * A successful drain is followed by real microphone exclusion, never an idle-only observation.
 * Caller closes in finally after candidate cleanup; ordinary task Stop monitoring then resumes.
 * The claim carries an optional liveness probe so a crashed reinit can never hold the mic. */
internal class SpeechPauseLease(
    private val claim: (Any, (() -> Boolean)?) -> Boolean,
    private val drain: suspend (Any) -> Boolean,
    private val reserve: (Any) -> Boolean,
    private val unreserve: (Any) -> Boolean,
    private val resume: (Any) -> Unit,
    private val alive: (() -> Boolean)? = null
) {
    private val token = Any()
    private var claimed = false
    var isHeld: Boolean = false
        private set
    suspend fun acquire() {
        check(!claimed)
        check(claim(token, alive)) { "Foreground capture already claimed" }
        claimed = true
        check(drain(token)) { "Passive microphone drain not acknowledged" }
        isHeld = reserve(token)
        check(isHeld) { "Microphone exclusion unavailable" }
    }
    fun close() {
        if (isHeld) { check(unreserve(token)) { "Microphone exclusion release unacknowledged" }; isHeld = false }
        if (claimed) { claimed = false; resume(token) }
    }
}
