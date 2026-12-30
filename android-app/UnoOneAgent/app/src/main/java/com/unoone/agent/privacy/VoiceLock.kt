package com.unoone.agent.privacy

import android.content.Context
import androidx.core.content.edit

/**
 * Voice lock: while on, a SPOKEN command can only read things back (the day, the time, what
 * you asked it to remember, a note search). Anything that acts — sending,
 * calling, opening, deleting, teaching, forgetting — is refused by voice and still works when
 * typed. It can be turned on by voice or typing, and turned OFF only by typing, so a voice
 * near the phone that is not yours cannot unlock it.
 *
 * It does not recognise WHO is speaking (that needs a speaker model this build does not have);
 * it limits what ANY voice can do. Rules and wording are pure and JVM-tested.
 */
object VoiceLock {
    private const val PREFS = "unoone_voice_lock"
    private const val KEY = "on"
    fun isOn(context: Context): Boolean = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
    fun set(context: Context, on: Boolean) { context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { putBoolean(KEY, on) } }

    const val TITLE = "Voice lock"
    const val CAPTION = "On: spoken commands can only read things back from this phone — sending, calling, opening, deleting, web lookups and anything that changes what UnoOne remembers are refused by voice and still work when typed. " +
        "Can be turned off only here or by typing \"voice lock off\". It does not recognise whose voice it is."

    /** Tools a spoken command may still run while locked: they only read. */
    val READ_ONLY_TOOLS = setOf("speak_response", "search_notes", "check_calendar", "check_calendar_conflict", "summarize_text")
    fun allows(tool: String): Boolean = tool in READ_ONLY_TOOLS

    const val BLOCKED = "Voice lock is on, so I did not do that by voice. Type it instead, or type \"voice lock off\"."
    const val OFF_BY_VOICE = "Voice lock can only be turned off by typing \"voice lock off\" or in Settings. It is still on."

    enum class Ask { TURN_ON, TURN_OFF, STATUS }
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val on = rx("^(?:turn\\s+on|enable|switch\\s+on)\\s+(?:the\\s+)?voice\\s+lock$|^voice\\s+lock\\s+on$|^lock\\s+(?:my\\s+|the\\s+)?voice(?:\\s+commands)?$|^turn\\s+voice\\s+lock\\s+on$")
    private val off = rx("^(?:turn\\s+off|disable|switch\\s+off)\\s+(?:the\\s+)?voice\\s+lock$|^voice\\s+lock\\s+off$|^unlock\\s+(?:my\\s+|the\\s+)?voice(?:\\s+commands)?$|^turn\\s+voice\\s+lock\\s+off$")
    private val status = rx("^is\\s+(?:the\\s+)?voice\\s+lock\\s+(?:on|off)$|^voice\\s+lock(?:\\s+status)?$")

    fun match(input: String): Ask? {
        val asked = input.contains('?')
        val clean = input.trim().trimEnd('?', '.', '!', ' ').replace(Regex("\\s+"), " ").replace(Regex("(?i)^please\\s+|\\s+please$"), "")
        if (clean.isEmpty() || clean.length > 40) return null
        return when {
            status.matches(clean) -> Ask.STATUS
            asked && (on.matches(clean) || off.matches(clean)) -> Ask.STATUS
            off.matches(clean) -> Ask.TURN_OFF
            on.matches(clean) -> Ask.TURN_ON
            else -> null
        }
    }

    /** What to say and whether the switch changes. [byVoice] = the sentence was spoken. */
    fun decide(ask: Ask, byVoice: Boolean, nowOn: Boolean): Pair<Boolean, String> = when (ask) {
        Ask.TURN_ON -> true to "Voice lock is on. By voice I will only read things back from this phone; to act or look something up, type it. Only typing can turn it off."
        Ask.TURN_OFF -> if (byVoice) nowOn to (if (nowOn) OFF_BY_VOICE else "Voice lock is already off.") else false to "Voice lock is off. Spoken commands work as before."
        Ask.STATUS -> nowOn to (if (nowOn) "Voice lock is on. By voice I only read things back from this phone." else "Voice lock is off.")
    }
}
