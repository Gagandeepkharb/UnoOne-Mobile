package com.unoone.agent.voice

/** Capture has independent ownership: never wait for native decode before stopping the mic.
 * Decoder release remains quarantined until its real worker acknowledges completion.
 */
internal suspend fun drainVoiceService(
    stopCapture: suspend () -> Unit,
    awaitDecoder: suspend () -> Unit,
    releaseDecoder: () -> Unit
) {
    stopCapture()
    awaitDecoder()
    releaseDecoder()
}
