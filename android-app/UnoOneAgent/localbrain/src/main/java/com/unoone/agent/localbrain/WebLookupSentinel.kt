package com.unoone.agent.localbrain

/**
 * 2026-12-20 owner universal-web cure: the CHAT lane's escape hatch to live facts. The model
 * decides (any topic, any phrasing) whether a question needs current information it doesn't
 * reliably know; if so it answers with exactly this sentinel line and the harness runs the
 * bounded on-device reader (RAGManager) and synthesizes the attributed answer. No keyword
 * lists — model-decided, works for any topic.
 */
object WebLookupSentinel {
    const val PREFIX = "USE_WEB_LOOKUP:"

    /** The search terms when the chat answer contains this sentinel, else null. */
    fun parse(chatAnswer: String): String? =
        chatAnswer.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith(PREFIX) }
            ?.removePrefix(PREFIX)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
}
