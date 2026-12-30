package com.unoone.agent.localbrain

/**
 * A snapshot of everything the local LLM should know before planning an action.
 * All fields are intentionally simple (strings / lists) so they serialize cleanly
 * into a text prompt without leaking full objects to the model.
 */
data class ContextSnapshot(
    val currentPackage: String = "",
    val currentActivity: String = "",
    val visibleText: String = "",
    val ocrText: String = "",
    val recentNotes: List<String> = emptyList(),
    val userMemory: String = "",
    /**
     * Learned from use (2026-11-16): earlier requests by this owner that the brain planned and
     * that then really succeeded, most similar first — worked examples for the planner.
     */
    val learnedExamples: List<String> = emptyList(),
    val activeSkills: List<String> = emptyList(),
    /** Last few commands the user issued (oldest→newest), for continuity/disambiguation. */
    val recentCommands: List<String> = emptyList(),
    /**
     * Recent turns of the ongoing chat thread (oldest→newest), role-prefixed and
     * length-capped upstream. Empty for threadless runs — the default keeps every
     * existing construction site unchanged.
     */
    val recentTurns: List<String> = emptyList(),
    /**
     * Recent notification-intake events (read-only, user-granted listener access), rendered as
     * data ("pkg: title — text"). Empty unless intake was granted and events arrived — the
     * default keeps every existing construction site unchanged.
     */
    val notificationEvents: List<String> = emptyList(),
    /** Human-readable result of the most recent tool execution, if any. */
    val lastToolResult: String = "",
    /**
     * The user's currently selected voice/TTS language code (e.g. "en", "hi"), surfaced to the
     * planner so it can keep its reply in the user's language. Not a screen/action fact — it does
     * not by itself fix the response language (the prompt directive does that); it only tells the
     * model which language the user is currently using.
     */
    val voiceLanguage: String = "",
    /**
     * 2026-11-14 p28 awareness leg (owner: chat must know current date/time, like UnoOne Power):
     * the live device clock as a human-readable line ("Friday, 14 November 2026, 7:42 PM (Asia/Kolkata, UTC+05:30)").
     * Computed fresh per turn — never cached — so "what's the time now" is answered from a verified
     * device fact, not the model's guess. Empty on any failure.
     */
    val clockLine: String = "",
    /** Approximate coarse location line from the user-granted provider. Empty unless granted+resolvable. */
    val locationLine: String = "",
    /** Per-app integration grants from the Your-apps manager, as "package=level" strings. Empty default. */
    val appGrants: List<String> = emptyList()
) {
    fun isEmpty(): Boolean =
        currentPackage.isBlank() &&
            currentActivity.isBlank() &&
            visibleText.isBlank() &&
            ocrText.isBlank() &&
            recentNotes.isEmpty() &&
            userMemory.isBlank() &&
            learnedExamples.isEmpty() &&
            activeSkills.isEmpty() &&
            recentCommands.isEmpty() &&
            recentTurns.isEmpty() &&
            notificationEvents.isEmpty() &&
            lastToolResult.isBlank() &&
            voiceLanguage.isBlank() &&
            clockLine.isBlank() &&
            locationLine.isBlank() &&
            appGrants.isEmpty()
}
