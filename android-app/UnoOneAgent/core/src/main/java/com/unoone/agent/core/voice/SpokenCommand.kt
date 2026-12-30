package com.unoone.agent.core.voice

import java.util.Locale

/**
 * How people actually speak to a phone (2026-11-29). The voice grammar accepted only an exact
 * sentence — "open whatsapp" worked, while "Open WhatsApp." (a full stop from the recogniser),
 * "please open YouTube", "open the camera" or "start YouTube" were all refused with a line of
 * engineering jargon. This tidies the heard sentence and finds the installed app the owner
 * meant. It adds no new authority: the same safety gates run on the tidied sentence.
 * Pure and JVM-tested; nothing here is Android-only.
 */
object SpokenCommand {
    private fun rx(p: String) = Regex(p, RegexOption.IGNORE_CASE)
    private val wake = rx("^(?:(?:hey|hi|ok|okay|hello)[, ]+)?(?:uno\\s*one|unoone|uno\\s*1|you\\s*know\\s*one)[,:.! ]+")
    private val polite = rx("^(?:please|pls|kindly|just|now|ok|okay|hey|" +
        "(?:can|could|would|will)\\s+(?:you|u)(?:\\s+please)?|i\\s+(?:want|need)\\s+you\\s+to|i\\s+(?:want|would\\s+like|wanna|need)\\s+to|i'd\\s+like\\s+(?:you\\s+)?to|go\\s+ahead\\s+and|zara)[, ]+")
    private val nameThenKo = rx("^\\S+\\s+ko\\s+(?:call|phone|message|msg)\\b")
    private val verbAndOneWord = rx("^(?:call|dial|open|launch|start|play|message|text|whatsapp)\\s+(?:my\\s+|the\\s+)?\\S+[.!?]?$")
    private val tail = rx("[, ]+(?:please|pls|for\\s+me|now|right\\s+now|quickly|thanks|thank\\s+you|na|zara)$")
    private val openHard = rx("^(?:open\\s+up|open|launch|khol(?:o|\\s+do)?)\\s+(.+)$")
    private val openSoft = rx("^(?:start|run|go\\s+to|goto|take\\s+me\\s+to|switch\\s+to|bring\\s+up|pull\\s+up|fire\\s+up|show\\s+me|show)\\s+(.+)$")
    private val openHindi = rx("^(.+?)\\s+(?:kholo|khol\\s+do|khol|chalu\\s+karo|chalao|open\\s+karo|open\\s+kar\\s+do|खोलो|खोल\\s+दो)$")

    /**
     * The least that is safe for every sentence: the wake word and the recogniser's closing full
     * stop go, and nothing else. A question mark stays (other rules read it), and no word of what
     * the owner said is removed, so notes, drafts and yes/no replies are passed on as spoken.
     */
    fun light(heard: String): String {
        val text = heard.trim().replace('\u2019', '\'').replace(Regex("\\s+"), " ")
        if (text.any { it == '"' || it == '\u201C' || it == '\u201D' }) return text
        return wake.replace(text, "").trimEnd('.', '!', ',', ' ').trim()
    }

    /**
     * For MATCHING only (is this "open X"? a weather, calendar or phone ask?): also drops
     * "please / can you / for me" and closing punctuation. Never passed on as the owner's words.
     */
    fun clean(heard: String): String {
        var text = heard.trim().replace('\u2019', '\'').replace(Regex("\\s+"), " ")
        // A quoted value is exact data for the careful grammar; leave such sentences as spoken.
        if (text.any { it == '"' || it == '\u201C' || it == '\u201D' }) return text
        text = text.trimEnd('.', '!', '?', ',', ' ')
        text = wake.replace(text, "")
        // A name is never tidied away: "Zara ko call karo", "call Zara", "open Now" keep their last or first word.
        repeat(3) { if (!nameThenKo.containsMatchIn(text)) text = polite.replace(text, "") }
        repeat(2) { if (!verbAndOneWord.matches(text)) text = tail.replace(text, "").trimEnd('.', '!', '?', ',', ' ') }
        text = text.trim()
        // Everyday ways of saying the few fixed things the device grammar knows.
        return when {
            rx("^(?:take|click|capture|shoot)\\s+(?:a|the|my)\\s+(?:photo|picture|pic|selfie|snap)$|^photo\\s+(?:kheencho|lo)$").matches(text) -> "open camera"
            rx("^(?:read|read\\s+out|tell\\s+me)\\s+(?:the|my|this)\\s+screen$|^what(?:'s|\\s+is)\\s+on\\s+(?:the|my|this)\\s+screen$|^read\\s+this$").matches(text) -> "read screen"
            rx("^go\\s+back$|^peeche\\s+jao$").matches(text) -> "go back"
            rx("^go\\s+(?:to\\s+)?(?:the\\s+)?home(?:\\s+screen)?$").matches(text) -> "go home"
            else -> text
        }
    }

    /** [sure] = the owner said open/launch, so an app that is not found deserves a plain "not found". */
    data class OpenAsk(val name: String, val sure: Boolean)

    /** The app name in a single "open X"-like sentence, or null. Compounds, links and quoted values are not for this. */
    fun openAsk(cleaned: String): OpenAsk? {
        if (cleaned.length > 60 || cleaned.any { it == '"' || it == '\n' }) return null
        if (rx("\\s(?:and|then|aur|phir)\\s|https?:|www\\.|\\.(?:com|in|org|net|ai|io)\\b").containsMatchIn(cleaned)) return null
        val hard = openHard.matchEntire(cleaned) ?: openHindi.matchEntire(cleaned)
        val raw = (hard ?: openSoft.matchEntire(cleaned) ?: return null).groupValues[1]
        // One app, plainly named. A condition, a choice, a "don't" or "X in Y" is not for this shortcut:
        // those go on to the careful grammar, which asks rather than guesses.
        if (rx("\\b(?:or|in|into|if|unless|not|never|don'?t|to|without|except|instead|when|while|after|before|on|with|using|agar|jab)\\b").containsMatchIn(raw)) return null
        val name = raw.trim().replace(rx("^(?:the|my|a|an|our|app|application)\\s+"), "").replace(rx("\\s+(?:app|application|aap)$"), "").trim()
        if (name.isEmpty() || name.split(' ').size > 4) return null
        return OpenAsk(name, hard != null)
    }

    /** Letters and digits only, lower case: "What's App." and "whatsapp" are the same name. */
    fun key(name: String): String = name.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

    /**
     * 2026-12-19 owner mandate (say-same chain): accents and homophones must not break app
     * resolution — "open whats up" heard for "open WhatsApp" still means the app. A loose
     * phonetic key: vowels dropped and repeated letters collapsed, so "whatsup", "whatsapp",
     * "watsapp" and "whats app" all collapse to the same shape. Deterministic, offline, and
     * applied only when the exact key finds nothing, so precise names never lose precision.
     */
    fun looseKey(name: String): String {
        val base = key(name).replace(Regex("[aeiou]"), "")
        return base.fold(StringBuilder()) { acc, ch ->
            if (acc.isEmpty() || acc.last() != ch) acc.append(ch) else acc
        }.toString().ifEmpty { key(name) }
    }

    data class App(val packageName: String, val label: String)
    sealed class Found {
        data class One(val app: App) : Found()
        /** Several installed apps carry exactly this name (two "Calendar"s); the caller picks by its own facts. */
        data class Several(val apps: List<App>) : Found()
        data object None : Found()
    }

    /** Spoken words for apps whose screen name differs from what people call them. */
    private val known = mapOf(
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"), "gmail" to listOf("com.google.android.gm"), "mail" to listOf("com.google.android.gm"),
        "email" to listOf("com.google.android.gm"), "chrome" to listOf("com.android.chrome"), "browser" to listOf("com.android.chrome", "com.mi.globalbrowser"),
        "youtube" to listOf("com.google.android.youtube"), "maps" to listOf("com.google.android.apps.maps"), "googlemaps" to listOf("com.google.android.apps.maps"),
        "playstore" to listOf("com.android.vending"), "googleplay" to listOf("com.android.vending"), "settings" to listOf("com.android.settings"),
        "camera" to listOf("com.android.camera", "com.google.android.GoogleCamera"), "phone" to listOf("com.google.android.dialer", "com.android.contacts"),
        "dialer" to listOf("com.google.android.dialer", "com.android.contacts"), "contacts" to listOf("com.google.android.contacts", "com.android.contacts"),
        "messages" to listOf("com.google.android.apps.messaging", "com.android.mms"), "sms" to listOf("com.google.android.apps.messaging", "com.android.mms"),
        "photos" to listOf("com.google.android.apps.photos", "com.miui.gallery"), "gallery" to listOf("com.miui.gallery", "com.google.android.apps.photos"),
        "calendar" to listOf("com.google.android.calendar", "com.xiaomi.calendar"), "clock" to listOf("com.android.deskclock", "com.google.android.deskclock"),
        "alarm" to listOf("com.android.deskclock", "com.google.android.deskclock"), "calculator" to listOf("com.miui.calculator", "com.google.android.calculator"),
        "files" to listOf("com.mi.android.globalFileexplorer", "com.google.android.apps.nbu.files"), "filemanager" to listOf("com.mi.android.globalFileexplorer"),
        "notes" to listOf("com.miui.notes", "com.google.android.keep"), "insta" to listOf("com.instagram.android"), "fb" to listOf("com.facebook.katana"),
        "x" to listOf("com.twitter.android"), "twitter" to listOf("com.twitter.android"), "music" to listOf("com.miui.player", "com.google.android.apps.youtube.music"))
    private val brand = Regex("^(?:google|mi|xiaomi|the|my)(?=.{3,})")

    private fun distanceAtMostOne(a: String, b: String): Boolean {
        if (kotlin.math.abs(a.length - b.length) > 1) return false
        var i = 0; var j = 0; var edits = 0
        while (i < a.length && j < b.length) {
            if (a[i] == b[j]) { i++; j++; continue }
            if (++edits > 1) return false
            when { a.length > b.length -> i++; a.length < b.length -> j++; else -> { i++; j++ } }
        }
        return edits + (a.length - i) + (b.length - j) <= 1
    }

    /** The installed app a spoken name means. Exact names win; looser fits are used only when exactly one app fits. */
    fun find(spoken: String, installed: List<App>): Found {
        val want = key(spoken)
        if (want.isEmpty()) return Found.None
        fun result(list: List<App>): Found? = when (list.distinctBy { it.packageName }.size) {
            0 -> null; 1 -> Found.One(list.first()); else -> Found.Several(list.distinctBy { it.packageName })
        }
        result(installed.filter { key(it.label) == want || it.packageName.equals(spoken.trim(), true) })?.let { return it }
        known[want]?.let { packages ->
            // The list is in order of preference: the first one that is installed is the answer.
            packages.firstNotNullOfOrNull { p -> installed.firstOrNull { it.packageName == p } }?.let { return Found.One(it) }
        }
        // Looser fits count only when exactly ONE installed app fits. Two candidates ("bank" with
        // two bank apps, "play" with Play Store and Play Games) means not found: never a pick.
        fun only(list: List<App>): Found? = list.distinctBy { it.packageName }.singleOrNull()?.let { Found.One(it) }
        // Say-same phonetic fit (2026-12-12 owner mandate): accents/homophones must not break
        // resolution — "whats up" heard for "WhatsApp" still means the app — but only when
        // exactly ONE installed app matches the loose shape AND the original first letters
        // agree, so unrelated short names never cross-match. Deterministic, offline.
        val wantLoose = looseKey(want)
        if (wantLoose.length >= 3) {
            installed.filter {
                val labelKey = key(it.label)
                looseKey(labelKey) == wantLoose && labelKey.firstOrNull() == want.firstOrNull()
            }.let { fits ->
                if (fits.isNotEmpty()) return only(fits) ?: Found.None
            }
        }
        // 2026-12-20 owner prefix tier ("even when accent fails, launch the closest"): loose
        // PREFIX match in either direction with a minimum shared prefix of 4 collapsed letters —
        // "whatsop" is a prefix of "WhatsApp Business"'s loose key ("whtsp") — so accent-truncated
        // names resolve to their closest real app while short unrelated words never cross-match.
        // Fails closed when two or more apps tie so it never silently picks the wrong one.
        if (wantLoose.length >= 4) {
            installed.filter {
                val labelKey = key(it.label)
                val labelLoose = looseKey(labelKey)
                val shared = minOf(wantLoose.length, labelLoose.length)
                ((labelLoose.startsWith(wantLoose) || wantLoose.startsWith(labelLoose)) && shared >= 4) &&
                    labelKey.firstOrNull() == want.firstOrNull()
            }.let { fits ->
                if (fits.isNotEmpty()) return only(fits) ?: Found.None
            }
        }
        val bare = brand.replace(want, "")
        installed.filter { app ->
            val label = key(app.label)
            brand.replace(label, "") == bare || (want.length >= 4 && (label.startsWith(want) || label.endsWith(want)))
        }.let { fits -> if (fits.isNotEmpty()) return only(fits) ?: Found.None }
        if (want.length >= 6) installed.filter { distanceAtMostOne(key(it.label), want) }.let { fits -> if (fits.isNotEmpty()) return only(fits) ?: Found.None }
        return Found.None
    }

    /** The grammar's refusals, in words a person can act on. Unknown text passes through unchanged.
     *  2026-12-19 unification: the old "no bounded native grammar" refusal is gone — unmatched
     *  phrasings enter the standard pipeline instead (VoiceRoute.Standard), so only genuine
     *  ambiguities and voice-specific hazards are worded here. */
    fun plain(reason: String): String = when {
        reason.startsWith("Installed app is unavailable") -> "I couldn't find that app on this phone. Say the name as it appears under its icon."
        reason.startsWith("More than one installed app") -> "More than one app has that name. Say the full name under its icon."
        reason.startsWith("Specify one exact") -> "Which app? Say, for example, \"open WhatsApp\"."
        reason.startsWith("Which installed app") -> "I couldn't tell which app is on screen. Open the app first, then ask again."
        reason.startsWith("Quote literal connectors") || reason.startsWith("Unbalanced quotes") || reason.startsWith("Use one bounded") ||
            reason.startsWith("Use at most") -> "That was more than I can do in one go by voice. Ask for one thing at a time."
        reason.startsWith("Negated or conditional") -> "I didn't act on that because it sounded like a \"don't\" or an \"if\". Say plainly what you want done."
        reason.startsWith("Underlying app") -> "I couldn't tell which app is on screen. Open the app first, then ask again."
        reason.startsWith("Protected credentials") -> "I don't do passwords, payments, deleting or final sends by voice. Please do that part yourself."
        reason.startsWith("Voice capture is disabled") -> "I missed that. Please say it again."
        reason.startsWith("No matching live review") || reason.startsWith("Say exactly confirm") -> "There is nothing waiting for a yes or no right now."
        else -> reason
    }
}
