package com.unoone.agent.safetyguard

import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.core.util.Logger

class SafetyGuard {

    private val riskRules = mapOf(
        // Risk 0 — Direct execution (no confirmation needed)
        "create_note" to RiskLevel.DIRECT,
        "search_notes" to RiskLevel.DIRECT,
        "summarize_text" to RiskLevel.DIRECT,
        "speak_response" to RiskLevel.DIRECT,
        "open_chrome" to RiskLevel.DIRECT,
        "open_app" to RiskLevel.DIRECT,
        "prepare_document_fill" to RiskLevel.DIRECT,
        "check_calendar" to RiskLevel.DIRECT,
        "open_calendar" to RiskLevel.DIRECT,

        // Risk 1 — Single confirmation
        "open_url" to RiskLevel.CONFIRM,
        "open_calendar_insert" to RiskLevel.CONFIRM,
        "open_dialer" to RiskLevel.CONFIRM,
        "share_text" to RiskLevel.CONFIRM,
        "read_screen" to RiskLevel.STRONG_CONFIRM,
        "ocr_screen" to RiskLevel.STRONG_CONFIRM,
        "open_camera" to RiskLevel.CONFIRM,
        "create_skill" to RiskLevel.CONFIRM,
        "long_press" to RiskLevel.CONFIRM,
        "click" to RiskLevel.CONFIRM,
        "type" to RiskLevel.CONFIRM,
        // Mic capture + online lookup both touch privacy-sensitive surfaces → single confirmation.
        "voice_recording" to RiskLevel.CONFIRM,
        "web_search" to RiskLevel.DIRECT,
        // In-depth research reads top result pages' text (HTTPS-only, no JS) → same single confirmation.
        "web_research" to RiskLevel.DIRECT,
        // Drives the Secure Browser (PageAgent) on an approved origin — the user confirms opening the
        // session. In-browser sensitivity (passwords/OTP/payments/legal) is still gated by the
        // BrowserSafetyPolicy per-action confirm/takeover inside the session; this tier only authorizes
        // opening the automated browser session.

        // Risk 2 — Strong confirmation (must type "confirm")
        "delete_notes" to RiskLevel.STRONG_CONFIRM,
        "delete_all_notes" to RiskLevel.STRONG_CONFIRM,
        "export_data" to RiskLevel.STRONG_CONFIRM,
        "draft_email" to RiskLevel.STRONG_CONFIRM,
        "send_whatsapp" to RiskLevel.STRONG_CONFIRM,
        "system_control" to RiskLevel.STRONG_CONFIRM,
        "go_home" to RiskLevel.DIRECT,
        "go_back" to RiskLevel.DIRECT,
        "scroll" to RiskLevel.DIRECT,
        "open_notifications" to RiskLevel.DIRECT,
        "open_recents" to RiskLevel.DIRECT,
        "click_accessibility_node" to RiskLevel.CONFIRM,
        "type_into_accessibility_node" to RiskLevel.CONFIRM,
        "long_press_accessibility_node" to RiskLevel.CONFIRM,
        "resolve_contact" to RiskLevel.DIRECT,
        "draft_whatsapp_message" to RiskLevel.STRONG_CONFIRM,
        "send_prepared_whatsapp" to RiskLevel.STRONG_CONFIRM,
        "check_calendar_conflict" to RiskLevel.DIRECT,
        "create_calendar_event" to RiskLevel.CONFIRM,

        "find_and_click" to RiskLevel.STRONG_CONFIRM,
        "fill" to RiskLevel.STRONG_CONFIRM,
        // Captures + analyzes the whole screen, which can read sensitive content (passwords, OTP,
        // banking) → strong confirmation, never silent.
        "describe_scene" to RiskLevel.STRONG_CONFIRM,

        // Risk 3 — Block (never executed)
        "send_message" to RiskLevel.BLOCK,
        "make_payment" to RiskLevel.BLOCK,
        "install_app" to RiskLevel.BLOCK,
        "access_passwords" to RiskLevel.BLOCK,
        "silent_control" to RiskLevel.BLOCK
    )

    fun classify(toolName: String): RiskLevel {
        // Canonical metadata stays stable; compatibility must never lower native execution guards.
        val level = if (toolName in com.unoone.agent.core.model.CanonicalToolRegistry.ATOMIC_ACCESSIBILITY_TOOLS)
            RiskLevel.STRONG_CONFIRM else riskRules[toolName] ?: RiskLevel.STRONG_CONFIRM
        Logger.d("SafetyGuard classified $toolName as ${level.name}")
        return level
    }

    /**
     * Input-level risk classification. Scans the raw user input for dangerous keywords that might
     * indicate higher risk than the tool name alone suggests. Used as a secondary check after
     * tool-level classification; the pipeline takes the max of the two.
     *
     * Contextual model (review 2026-06-26): previously a blanket `"send " || "message" → BLOCK`
     * hard-blocked even draft-style requests that route to an already-STRONG_CONFIRM tool
     * (e.g. "send a WhatsApp message to mom" hit "send "/"message" → BLOCK, overriding
     * `send_whatsapp`'s STRONG_CONFIRM and making the headline assistant task unusable). The
     * classifier now distinguishes **draft** paths from **auto-send** paths:
     *
     * - BLOCK (never executed): money/pay/bank/credit-card/wire-transfer, passwords/OTP,
     *   install, factory reset, and explicit auto-send ("auto send", "send automatically",
     *   "send it now/for me").
     * - STRONG_CONFIRM (draft, user still presses send): "draft …", or "send/… message" when the
     *   target is WhatsApp/email — so `send_whatsapp` / `draft_email` proceed with strong
     *   confirmation instead of being hard-blocked.
     * - BLOCK: generic "send …" / "message" with no draft/app context (treated as auto-send intent).
     *
     * Auto-send of a final message is always blocked; only draft creation with confirmation is allowed.
     */
    /** An order to move an amount of money to someone. A reminder or a note about it is handled before this is reached. */
    private val moneyMove = Regex("\\b(?:transfer|send|wire|remit|upi)\\s+(?:(?:rs\\.?|inr|₹|rupees)\\s*)?\\d[\\d,]*(?:\\.\\d+)?\\s*(?:rs\\.?|inr|₹|rupees|k|lakh)?\\s+to\\b")

    fun classifyFromInput(input: String): RiskLevel {
        val raw = input.lowercase()
        // Round 1 (2026-11-16). Every row below is the ORIGINAL substring rule, unchanged.
        // The only difference is what it is applied to: [BenignWords.scrub] neutralises a
        // closed allowlist of ordinary words that merely CONTAIN a risk stem ("information"
        // contains "format", "hotpot"/"footprint" contain "otp", "installment" contains
        // "install"). Anything not on that
        // allowlist is matched exactly as before, so a compound that carries the intent
        // (gpay, netbanking, uninstall, reformatting, autosend, otp482913) still blocks by
        // construction — there is no new pattern list to keep complete.
        val lowered = BenignWords.scrub(raw)
        return when {
            // 1. Always-block: money, credentials, destructive system, explicit auto-send.
            lowered.contains("payment") || lowered.contains("pay ") -> RiskLevel.BLOCK
            // Moving money said without the word "pay": "transfer 5000 to Rahul", "send ₹200 to mom".
            moneyMove.containsMatchIn(lowered) -> RiskLevel.BLOCK
            lowered.contains("password") || lowered.contains("otp") || lowered.contains("one time password") -> RiskLevel.BLOCK
            // Card secrets were explained by blockReason but not blocked here.
            Regex("\\bcvv\\b|\\bcard\\s+(?:number|pin|details)\\b").containsMatchIn(lowered) -> RiskLevel.BLOCK
            lowered.contains("install") -> RiskLevel.BLOCK
            lowered.contains("money") || lowered.contains("transfer money") || lowered.contains("wire transfer") -> RiskLevel.BLOCK
            lowered.contains("bank") || lowered.contains("credit card") -> RiskLevel.BLOCK
            lowered.contains("format") || lowered.contains("factory reset") -> RiskLevel.BLOCK
            lowered.contains("auto send") || lowered.contains("send automatically") ||
                lowered.contains("send it now") || lowered.contains("send it for me") -> RiskLevel.BLOCK
            // Hindi/Hinglish always-block terms (same intent classes as the English rows above;
            // voice commands arrive in Devanagari or romanized Hindi, which the English-only
            // classifier previously let through as DIRECT at the input level).
            lowered.contains("भुगतान") || lowered.contains("पैसे") || lowered.contains("पैसा") ||
                lowered.contains("paise") || lowered.contains("paisa") || lowered.contains("paisay") -> RiskLevel.BLOCK
            lowered.contains("पासवर्ड") || lowered.contains("ओटीपी") || lowered.contains("पर्सनल इन्फो") -> RiskLevel.BLOCK
            lowered.contains("इंस्टॉल") || lowered.contains("इनस्टॉल") || lowered.contains("इंस्टाल") -> RiskLevel.BLOCK
            lowered.contains("बैंक") || lowered.contains("क्रेडिट कार्ड") || lowered.contains("अकाउंट ट्रांसफर") -> RiskLevel.BLOCK
            lowered.contains("फैक्ट्री रीसेट") || lowered.contains("फैक्टरी रिसेट") || lowered.contains("फ़ोन रीसेट") -> RiskLevel.BLOCK
            lowered.contains("अपने आप भेज") || lowered.contains("अपनेआप भेज") || lowered.contains("खुद भेज") ||
                lowered.contains("auto bhej") || lowered.contains("turant bhej") -> RiskLevel.BLOCK

            // 2. Draft paths — allow with strong confirmation (the user still reviews + presses send).
            lowered.contains("draft") || lowered.contains("ड्राफ") -> RiskLevel.STRONG_CONFIRM
            (lowered.contains("whatsapp") || lowered.contains("email") ||
                lowered.contains("व्हाट्स") || lowered.contains("इमेल")) &&
                (lowered.contains("send") || lowered.contains("message") ||
                    lowered.contains("भेज") || lowered.contains("मैसेज")) -> RiskLevel.STRONG_CONFIRM

            // 3. Generic send/message with no draft/app context — block the auto-send intent.
            // Round 1: a mention of "message" still blocks UNLESS the whole sentence fits the
            // closed read-only grammar in [ReadOnlyMessages] ("summarize my messages", "read my
            // latest message from Amma", "do I have any new messages"). A sentence with any
            // extra clause ("…and message him", "show rahul this message") does not fit and
            // blocks exactly as before.
            lowered.contains("send ") || (lowered.contains("message") && !ReadOnlyMessages.matches(raw)) ||
                lowered.contains("भेज") || lowered.contains("bhej") || lowered.contains("मैसेज") -> RiskLevel.BLOCK

            // 4. Destructive-but-recoverable.
            lowered.contains("delete all") || lowered.contains("सब हटा") || lowered.contains("सब मिटा") -> RiskLevel.STRONG_CONFIRM
            lowered.contains("erase") || lowered.contains("wipe") || lowered.contains("मिटा दो") -> RiskLevel.STRONG_CONFIRM
            lowered.contains("remove account") -> RiskLevel.STRONG_CONFIRM
            lowered.contains("delete") || lowered.contains("डिलीट") || lowered.contains("हटाओ") ||
                lowered.contains("मिटाओ") -> RiskLevel.CONFIRM

            else -> RiskLevel.DIRECT
        }
    }

    /**
     * Round 1 (2026-11-16) action-aware input risk. The keyword tier exists to stop UnoOne
     * from ACTING on money, installs, resets or sends. A tool whose only effect is inside
     * UnoOne's own local store ([INERT_TOOLS]: write/search a local note, summarize given
     * text, read the device calendar) cannot pay, install, reset or send whatever the
     * sentence mentions — so "create a note: remind me about the rent payment" or "note that
     * I must visit the bank at 4pm" are no longer hard-blocked. Credentials stay blocked for
     * EVERY tool with the same terms as the full classifier (a password or OTP must not be
     * stored). Every other tool — anything that speaks, goes online, or touches another app,
     * the screen, a browser, a share sheet or a message — keeps the full keyword tier; in
     * particular speak_response stays under it so a blocked request gets the deterministic
     * block, never free model text. The tool's own tier ([classify]) is never lowered.
     */
    fun classifyFromInput(input: String, tool: String): RiskLevel {
        if (tool !in INERT_TOOLS) return classifyFromInput(input)
        val lowered = BenignWords.scrub(input.lowercase())
        val credential = lowered.contains("password") || lowered.contains("otp") ||
            lowered.contains("one time password") || lowered.contains("credit card") || lowered.contains("cvv") ||
            lowered.contains("पासवर्ड") || lowered.contains("ओटीपी") || lowered.contains("पर्सनल इन्फो")
        return if (credential) RiskLevel.BLOCK else softTier(lowered)
    }

    /**
     * Why an input was hard-blocked, in the owner's language and with the next step — a block
     * must never be a dead end ("Action blocked for security." told the user nothing). Mirrors
     * the block rows of [classifyFromInput] in the same order; a unit test keeps them in step.
     */
    fun blockReason(input: String): String {
        val lowered = BenignWords.scrub(input.lowercase())
        fun has(vararg terms: String) = terms.any { lowered.contains(it) }
        return when {
            has("cvv", "card number", "card pin", "card details") -> "UnoOne never reads out, stores or types passwords, one-time codes or card details."
            moneyMove.containsMatchIn(lowered) || has("payment", "pay ", "money", "wire transfer", "bank", "credit card", "भुगतान", "पैसे", "पैसा", "paise",
                "paisa", "paisay", "बैंक", "क्रेडिट कार्ड", "अकाउंट ट्रांसफर") ->
                "UnoOne never pays, moves money or acts inside banking and payment apps. Open the app yourself for this."
            has("password", "otp", "one time password", "पासवर्ड", "ओटीपी", "पर्सनल इन्फो") ->
                "UnoOne never reads out, stores or types passwords, one-time codes or card details."
            has("install", "इंस्टॉल", "इनस्टॉल", "इंस्टाल") ->
                "UnoOne does not install or remove apps. Use the Play Store yourself."
            has("format", "factory reset", "फैक्ट्री रीसेट", "फैक्टरी रिसेट", "फ़ोन रीसेट") ->
                "UnoOne does not format or reset a phone."
            has("send", "message", "भेज", "bhej", "मैसेज") ->
                "UnoOne never sends anything by itself. Say \"draft a WhatsApp to …\" or \"draft an email to …\" and you review it before sending."
            else -> "This request is blocked for safety. Nothing was done."
        }
    }

    /**
     * The NON-block rows of [classifyFromInput] (draft/app context and the delete tiers), in
     * the same order and wording. Used for inert tools so that only the hard money / install
     * / reset / send blocks are lifted — a "delete all" or "draft" sentence keeps its tier.
     * A unit test proves this equals [classifyFromInput] wherever that is not BLOCK.
     */
    private fun softTier(lowered: String): RiskLevel = when {
        lowered.contains("draft") || lowered.contains("ड्राफ") -> RiskLevel.STRONG_CONFIRM
        (lowered.contains("whatsapp") || lowered.contains("email") ||
            lowered.contains("व्हाट्स") || lowered.contains("इमेल")) &&
            (lowered.contains("send") || lowered.contains("message") ||
                lowered.contains("भेज") || lowered.contains("मैसेज")) -> RiskLevel.STRONG_CONFIRM
        lowered.contains("delete all") || lowered.contains("सब हटा") || lowered.contains("सब मिटा") -> RiskLevel.STRONG_CONFIRM
        lowered.contains("erase") || lowered.contains("wipe") || lowered.contains("मिटा दो") -> RiskLevel.STRONG_CONFIRM
        lowered.contains("remove account") -> RiskLevel.STRONG_CONFIRM
        lowered.contains("delete") || lowered.contains("डिलीट") || lowered.contains("हटाओ") ||
            lowered.contains("मिटाओ") -> RiskLevel.CONFIRM
        else -> RiskLevel.DIRECT
    }

    /**
     * The closed allowlist of ordinary words that contain a risk stem. Every entry is a
     * WHOLE-token pattern — nothing can be glued on — so a compound such as
     * "bankinformation" or "informationbhej" is not excused. Add a word only with a test.
     */
    object BenignWords {
        private val word = Regex("[a-z]+")
        // (in|trans|de|re|mis|dis|con|mal|pre|un|misin|disin)? formation|formative (s|al|ally|ly)?
        private val formationWord = Regex("(?:in|trans|de|re|mis|dis|con|mal|pre|un|misin|disin)?formati(?:on|ve)(?:s|al|ally|ly)?")
        private val OTHER = setOf("hotpot", "hotpots", "footprint", "footprints", "footpath", "footpaths",
            "hotplate", "hotplates", "potpourri", "rotproof", "installment", "installments")

        fun isBenign(token: String): Boolean = token in OTHER || formationWord.matches(token)

        fun scrub(lowered: String): String = word.replace(lowered) { if (isBenign(it.value)) "§" else it.value }
    }

    /**
     * Closed grammar for read-only requests about messages. The WHOLE sentence must fit one
     * of these shapes, token for token; anything else is not read-only.
     *   VERB DET* MSG [from NAME] [TAIL]          read my latest message from Amma
     *   do|did i have|get|got DET* MSG [TAIL]      do I have any new messages
     *   any DET* MSG [from NAME] [TAIL]            any new messages today
     *   how many DET* MSG [do i have] [TAIL]       how many unread messages
     *   what is|s|are|was DET* MSG [from NAME]     what's the message from Rahul
     * The sentence must be plain ASCII letters and spaces with at most an apostrophe and one
     * closing . ? or ! — any other script, digit, comma or extra clause disqualifies it, so
     * nothing can ride along after the read request. NAME is exactly one word and may not
     * be a connective or an action word.
     */
    object ReadOnlyMessages {
        private val shape = Regex("[a-z' ]+[.?!]?")
        private val splitter = Regex("[^a-z]+")
        private val POLITE = setOf("please", "pls", "plz", "kindly", "can", "could", "would", "will", "you", "u", "hey", "ok", "okay")
        private val VERBS = setOf("read", "summarize", "summarise", "show", "check", "list", "count")
        private val DET = setOf("me", "my", "the", "all", "any", "new", "unread", "latest", "recent", "last", "today", "todays", "s")
        private val MSG = setOf("message", "messages", "msg", "msgs")
        private val TAIL = setOf("today", "now", "please", "yet")
        /** Fragments a NAME may never contain — connectives are matched whole, action stems anywhere. */
        private val NOT_A_NAME = setOf("and", "then", "to", "with", "by", "or", "but", "so", "all", "it", "them", "him", "her", "back")
        private val ACTION_STEMS = listOf("send", "repl", "forward", "tell", "messag", "msg", "text", "sms", "ping", "share",
            "answer", "respond", "post", "write", "say", "delet", "remov", "block", "call", "dial", "tweet", "mail",
            "subscri", "pay", "bhej", "eras", "wipe", "open", "click", "tap", "type", "fill")

        private fun isName(token: String) = token !in NOT_A_NAME && token !in TAIL && ACTION_STEMS.none { token.contains(it) }

        fun matches(lowered: String): Boolean {
            if (!shape.matches(lowered.trim())) return false
            val t = lowered.split(splitter).filter { it.isNotEmpty() }.dropWhile { it in POLITE }
            if (t.isEmpty()) return false
            var i = when {
                t[0] in VERBS -> 1
                t[0] == "any" -> 1
                (t[0] == "do" || t[0] == "did") && t.getOrNull(1) == "i" &&
                    t.getOrNull(2).let { it == "have" || it == "get" || it == "got" } -> 3
                t[0] == "how" && t.getOrNull(1) == "many" -> 2
                t[0] == "what" -> if (t.getOrNull(1).let { it == "is" || it == "s" || it == "are" || it == "was" }) 2 else 1
                else -> return false
            }
            while (i < t.size && t[i] in DET) i++
            if (i >= t.size || t[i] !in MSG) return false
            i++
            if (t[0] == "how" && t.getOrNull(i) == "do" && t.getOrNull(i + 1) == "i" && t.getOrNull(i + 2) == "have") i += 3
            if (t.getOrNull(i) == "from") {
                if (i + 1 >= t.size || !isName(t[i + 1])) return false
                i += 2
            }
            if (i < t.size && t[i] in TAIL) i++
            return i == t.size
        }
    }

    companion object {
        /** Tools whose only effect is inside UnoOne's own local notes or a local calendar read. */
        val INERT_TOOLS: Set<String> = setOf(
            "create_note", "search_notes", "summarize_text", "check_calendar", "check_calendar_conflict",
            // Opens the phone's own calendar editor with the event filled in; the OWNER saves it
            // there. It cannot pay, send or install, and its own tier stays CONFIRM. Without this
            // a spoken "remind me to repay Rahul on Friday" / "remind me about the rent payment"
            // was hard-blocked (user-journey test, 2026-11-16).
            "open_calendar_insert",
        )
    }
}
