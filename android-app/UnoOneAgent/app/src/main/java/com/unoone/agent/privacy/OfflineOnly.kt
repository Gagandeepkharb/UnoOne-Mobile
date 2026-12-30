package com.unoone.agent.privacy

import android.content.Context
import androidx.core.content.edit

/**
 * The one "Offline only" switch (owner Round 3). UnoOne's data never leaves the phone; the
 * only thing that ever goes out is a QUESTION, when a web lookup is asked for. With this
 * switch on, nothing goes out at all: web search and web research answer "Offline only is
 * on" instead of looking anything up. With it off, every answer that used the web starts
 * with a plain line saying what was sent and where ([onlineNotice]).
 *
 * The rules and wording are pure and JVM-tested; only [isOn]/[set] touch preferences.
 */
object OfflineOnly {
    private const val PREFS = "unoone_network"
    private const val KEY = "offline_only"

    fun isOn(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)

    /** 2026-12-19 owner directive: background answers via the on-device bounded reader are the
     *  DEFAULT for question-shaped asks ("use the web on the backend and give us real info") —
     *  attributed, never silent, and subordinate to the Offline only switch (which still blocks
     *  every online tool). The Settings switch turns the reader off for users who want Chrome-only. */
    fun readerEnabled(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getBoolean("external_research_reader_v1", true)
    fun setReader(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean("external_research_reader_v1", enabled) }
    }

    fun set(context: Context, on: Boolean) {
        // commit(): the very next request must already see the new value.
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit(commit = true) { putBoolean(KEY, on) }
    }

    const val TITLE = "Offline only"
    const val CAPTION = "On: UnoOne does not go online for any request — web search, research and opening web pages are refused, " +
        "and nothing leaves this phone. Off: search terms and normal connection details may reach external services. " +
        "Model and voice downloads you start yourself in Settings are not affected."

    /** Every tool that makes UnoOne reach the internet. All are refused while the switch is on. */
    val ONLINE_TOOLS = setOf("web_search", "web_research", "open_url")
    fun what(tool: String): String = when (tool) {
        "web_search" -> "web search"; "web_research" -> "web research"; else -> "opening web pages"
    }

    /** What a web tool answers while the switch is on. Nothing was sent. */
    fun blocked(what: String): String =
        "Offline only is on, so I did not look that up — nothing left this phone. " +
            "To allow $what, say \"allow web lookups\" or turn off Offline only in Settings."

    /** First line of every answer that used the web. */
    fun onlineNotice(sentTo: String): String =
        "🌐 Online lookup: $sentTo. Search terms or feed settings and network metadata may be shared."

    const val SEARCH_PROVIDER = "Google Search in Chrome"
    const val NEWS_PROVIDER = "Google News"
    const val RESEARCH_PROVIDER = "DuckDuckGo and the pages it listed"

    enum class Ask { TURN_ON, TURN_OFF, STATUS }

    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val on = rx("^(?:go|stay|switch\\s+to|switch\\s+on|turn\\s+on|enable)\\s+offline(?:\\s+only)?(?:\\s+mode)?$|^offline\\s+(?:only|mode)(?:\\s+mode)?\\s+on$|" +
        "^turn\\s+offline\\s+(?:only|mode)\\s+on$|^(?:don'?t|do\\s+not)\\s+use\\s+the\\s+internet$|^offline\\s+ho\\s+jao$|^internet\\s+band\\s+karo$|^ऑफलाइन\\s+हो\\s+जाओ$|" +
        "^(?:please\\s+)?(?:don'?t|do\\s+not|never)\\s+go\\s+online$|^(?:please\\s+)?(?:stop|block|disable|turn\\s+off)\\s+web\\s+(?:lookups?|search(?:es)?|access)$|^sirf\\s+offline$")
    private val off = rx("^(?:turn\\s+off|switch\\s+off|disable|stop|leave|exit)\\s+offline(?:\\s+only)?(?:\\s+mode)?$|^offline\\s+(?:only|mode)(?:\\s+mode)?\\s+off$|" +
        "^turn\\s+offline\\s+(?:only|mode)\\s+off$|^go\\s+back\\s+online$|^allow\\s+(?:the\\s+)?(?:internet|web\\s+research)$|" +
        "^(?:please\\s+)?(?:allow|enable|turn\\s+on)\\s+web\\s+(?:lookups?|search(?:es)?|access)$|^(?:please\\s+)?(?:go|you\\s+can\\s+go)\\s+online$")
    private val status = rx("^(?:are\\s+you|is\\s+unoone|am\\s+i)\\s+(?:online|offline)(?:\\s+only)?(?:\\s+(?:now|right\\s+now))?$|^is\\s+offline\\s+only\\s+(?:on|off)$|^offline\\s+only\\s+status$|" +
        "^(?:what|did\\s+anything)\\s+(?:leaves?|left)\\s+(?:this|my)\\s+phone$|^does\\s+(?:anything|my\\s+data)\\s+leave\\s+(?:this|my)\\s+phone$|" +
        "^offline\\s+only(?:\\s+mode)?$|^is\\s+offline\\s+(?:only|mode)\\s+(?:on|off|enabled)$|^can\\s+you\\s+go\\s+(?:online|offline)$")

    /** Only a whole sentence that is about the switch matches; anything else is not for this lane. */
    fun match(input: String): Ask? {
        val asked = input.contains('?') || input.contains('？')
        val clean = input.trim().replace('\u2019', '\'').replace("…", "").trimEnd('?', '？', '.', '!', ' ').trim().replace(Regex("\\s+"), " ")
            // A speech recogniser often writes "off line" / "on line" as two words.
            .replace(Regex("(?i)\\boff\\s+line\\b"), "offline").replace(Regex("(?i)\\bon\\s+line\\b"), "online")
            .replace(Regex("(?i)^(?:ok(?:ay)?|yes|please|unoone|uno one)[, ]+"), "").replace(Regex("(?i)\\s+(?:please|now)$"), "")
        if (clean.isEmpty() || clean.length > 60) return null
        return when {
            status.matches(clean) -> Ask.STATUS
            // A question about the switch never flips it ("go online?", "stay offline?").
            asked && (off.matches(clean) || on.matches(clean)) -> Ask.STATUS
            off.matches(clean) -> Ask.TURN_OFF
            on.matches(clean) -> Ask.TURN_ON
            else -> null
        }
    }

    fun reply(ask: Ask, nowOn: Boolean): String = when (ask) {
        Ask.TURN_ON -> "Offline only is on. I will not go online for anything, and nothing leaves this phone."
        Ask.TURN_OFF -> "Offline only is off. When you ask me to look something up or open a web page, only what that needs goes out, and I will say so each time."
        Ask.STATUS -> if (nowOn) "Offline only is on. I am not going online, and nothing leaves this phone. Say \"allow web lookups\" to change that."
            else "Offline only is off. Your notes, messages and memory stay on this phone. What goes out is only what a web lookup or a web page you ask me to open needs, and I say so each time. Say \"go offline only\" to stop that."
    }
}
