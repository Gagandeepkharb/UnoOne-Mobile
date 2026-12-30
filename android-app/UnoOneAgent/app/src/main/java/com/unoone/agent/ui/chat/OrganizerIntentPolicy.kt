package com.unoone.agent.ui.chat

/** Exact leading user intent only; never called on document/notification/model output. */
object OrganizerIntentPolicy {
    enum class Kind { MORNING, DAY, EVENING, REMINDER }
    data class Request(val kind: Kind, val original: String, val reminderTitle: String = "")
    fun route(input: String): Request? {
        val clean = input.trim().take(2000)
        val normalized = clean.lowercase().trimEnd('.', '!', '?')
        val kind = when (normalized) {
            "morning briefing", "my morning briefing", "show my morning briefing", "give me a morning briefing" -> Kind.MORNING
            "organize my day", "organise my day", "plan my day", "help me organize my day" -> Kind.DAY
            "evening review", "review my day", "show my evening review" -> Kind.EVENING
            else -> if (Regex("^remind me(?:\\s|$)").containsMatchIn(normalized)) Kind.REMINDER else return null
        }
        return Request(kind, clean, if (kind == Kind.REMINDER) clean.replaceFirst(Regex("(?i)^remind me(?:\\s+to\\b)?\\s*"), "") else "")
    }
}
