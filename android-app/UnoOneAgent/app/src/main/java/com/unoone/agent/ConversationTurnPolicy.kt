package com.unoone.agent

import com.unoone.agent.storage.entity.ConversationTurnEntity

/** Pure, JVM-tested rules for what is written to a conversation thread. */
internal object ConversationTurnPolicy {
    const val VOICE_ECHO_WINDOW_MS = 120_000L

    /**
     * True when [content] is the run-start copy of a spoken command that voice intake already
     * recorded in this thread: same text, both voice, different session, and it is still the
     * LATEST turn (nothing was said in between), within [VOICE_ECHO_WINDOW_MS].
     */
    fun isVoiceEcho(
        role: String,
        content: String,
        inputType: String,
        sessionId: String,
        latest: ConversationTurnEntity?,
        now: Long,
    ): Boolean = latest != null && role == "user" && inputType == "voice" &&
        latest.role == "user" && latest.inputType == "voice" && latest.sessionId != sessionId &&
        latest.content == content && now - latest.createdAt in 0..VOICE_ECHO_WINDOW_MS
}
