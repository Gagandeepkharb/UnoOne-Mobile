package com.unoone.agent.life

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal enum class DigestReadiness {
    READY, BLOCKED, DISCONNECTED, LOCKED;

    companion object {
        const val LOCKED_NOTICE = "Your phone stayed locked or asleep. This WhatsApp update was skipped."
    }
}

/** Only poll before reading content or opening WhatsApp. Never replay a draft or a tap. */
internal suspend fun awaitDigestReadiness(
    wait: suspend (Long) -> Unit = { delay(it) },
    inspect: () -> DigestReadiness
): DigestReadiness {
    val delays = longArrayOf(3_000, 7_000, 20_000, 30_000, 60_000, 60_000, 60_000)
    for (pause in delays) {
        currentCoroutineContext().ensureActive()
        when (val state = inspect()) {
            DigestReadiness.READY, DigestReadiness.BLOCKED -> return state
            else -> wait(pause)
        }
    }
    currentCoroutineContext().ensureActive()
    return inspect()
}
