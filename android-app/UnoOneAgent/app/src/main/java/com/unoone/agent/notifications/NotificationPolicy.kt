package com.unoone.agent.notifications

import java.security.MessageDigest

/** Process-local, bounded duplicate suppression. Updates with changed content are new evidence.
 * Hashes only; no extra content archive and no replay after restart or disabled intake.
 */
internal class NotificationDedupPolicy(private val capacity: Int = 256, private val ttlMs: Long = 600_000) {
    private data class Seen(val digest: String, val at: Long)
    private val seen = linkedMapOf<String, Seen>()
    private fun digest(vararg values: String) = MessageDigest.getInstance("SHA-256")
        .digest(values.joinToString("\u0000").toByteArray()).joinToString("") { "%02x".format(it) }
    fun isDuplicate(key: String, title: String, text: String, now: Long): Boolean {
        seen.entries.removeAll { now - it.value.at !in 0 until ttlMs }
        return seen[digest(key)]?.digest == digest(title, text)
    }
    fun record(key: String, title: String, text: String, now: Long) {
        val hashed = digest(key)
        seen.remove(hashed)
        seen[hashed] = Seen(digest(title, text), now)
        while (seen.size > capacity) seen.remove(seen.keys.first())
    }
}

/** Read-only triage hint, not verified importance or authority. Consumers must show the reason,
 * source and timestamp, and must never perform an action based on a keyword in outside text.
 */
object NotificationUrgencyPolicy {
    data class Hint(val rank: Int, val label: String, val reason: String)
    fun classify(title: String, text: String): Hint {
        val content = "${title.take(160)} ${text.take(300)}"
        return when {
            Regex("\\b(?:urgent|emergency|fraud|security alert)\\b", RegexOption.IGNORE_CASE).containsMatchIn(content) ->
                Hint(2, "Attention suggested", "Source text contains an urgency/security keyword; unverified")
            Regex("\\b(?:reminder|due|meeting|appointment|missed call)\\b", RegexOption.IGNORE_CASE).containsMatchIn(content) ->
                Hint(1, "Time-related", "Source text mentions a reminder or time-related event; unverified")
            else -> Hint(0, "Other", "No urgency keyword in the captured excerpt")
        }
    }
}


/**
 * Round 1 (2026-11-16): redaction applied AT CAPTURE, before a notification is stored —
 * so a one-time code or an account/card identifier is kept out of the encrypted store, the
 * model prompt, notes and the vault mirror. Pure (strings only), JVM-tested, and written
 * with character tests rather than regex word-boundaries so it behaves the same on the
 * JVM and on Android's ICU regex engine (all Unicode decimal digits count as digits).
 *
 * 1. One-time codes, ANY app, in two strengths:
 *    - STRONG context (otp, one-time, passcode, password, pin, 2fa, "your code", "code is",
 *      verification/security/login code, Hindi ओटीपी / कोड / पिन / पासवर्ड): EVERY token that
 *      contains a digit is masked, plus short all-capital codes — whatever the separators
 *      or script. Only amounts with a currency marker (Rs / INR / ₹) are kept.
 *    - WEAK context (a bare "code", verify, login, sign in, confirm, token, key, security
 *      number): only code-SHAPED tokens are masked — 4–8 digits, alone or split into
 *      groups — so a booking confirmation keeps its date and guest count.
 * 2. Account/card identifiers, ANY app (bank alerts also arrive by SMS, mail and chat):
 *    masked forms (XX4821, *4821, …4821), a digit-bearing token within a few words after
 *    an account / card / customer / loan label, any 13–19 digit number, and grouped card
 *    numbers.
 * 3. Finance apps ([com.unoone.agent.safety.FinanceApps], the App Manager's own pin)
 *    additionally have every remaining token with 6+ consecutive digits masked unless it
 *    is a currency amount. Finance apps remain READ-only watchers, never drivable.
 *
 * HONEST LIMIT: this is pattern matching, not a guarantee. A code sent with no context
 * word at all, or a secret in a shape not listed here, is not recognised (known: UPI
 * addresses such as name@bank are kept as written). The bias is deliberate — a wrongly
 * masked number costs one detail; a stored OTP is a real leak.
 */
object NotificationRedaction {
    const val MASK = "••••"

    data class Redacted(val title: String, val text: String, val reason: String?)

    private val STRONG_WORDS = setOf("otp", "otps", "totp", "passcode", "passcodes", "password", "passwords",
        "pin", "pins", "mpin", "tpin", "upin", "cvv", "onetimepassword")
    private val STRONG_PHRASES = listOf("one time pass", "one-time pass", "onetime pass", "one time pin", "one-time pin",
        "one time code", "one-time code", "verification code", "security code", "login code", "auth code",
        "authentication code", "confirmation code", "o.t.p", "ओटीपी", "ओ.टी.पी", "वन टाइम", "कोड", "पिन", "पासवर्ड")
    private val WEAK_WORDS = setOf("code", "codes", "verify", "verifying", "verification", "login", "signin",
        "confirm", "token", "key", "authenticate", "authentication")
    private val WEAK_PHRASES = listOf("log in", "sign in", "security number", "2fa", "two-factor", "two factor")
    /** A "code" after one of these is a label, not a secret (pin code, error code, promo code…). */
    private val NON_SECRET_CODE = setOf("pin", "pincode", "error", "promo", "coupon", "discount", "zip", "postal",
        "area", "country", "qr", "bar", "referral", "product", "tracking", "order", "pnr", "status")
    private val CURRENCY_WORDS = setOf("rs", "inr", "₹", "rupees", "rupee", "usd", "$", "eur", "€")
    private val ID_LABELS = setOf("a/c", "ac", "acc", "acct", "account", "card", "customer", "cust", "loan", "aadhaar", "aadhar")
    private val ID_FILLERS = setOf("no", "number", "num", "ending", "in", "with", "is", "id", "", "#", "last", "digits", "four")
    private val wordSplit = Regex("[^\\p{L}]+")
    private val decimalAmount = Regex("\\p{Nd}[\\p{Nd},]*\\.\\p{Nd}{2}")
    /** "Never share your OTP/PIN" boilerplate is advice, not a code message. */
    private val shareBoilerplate = Regex("(?i)(?:never|do not|don't|dont|do n't)\\s+(?:share|disclose|reveal)[^.!\\n]{0,60}")
    private val gluedLabel = Regex("(?i)(?:a/c|acct?|account|card)[^\\p{L}\\p{Nd}]*[x*•]*\\p{Nd}{3,}.*")

    private fun letters(s: String): List<String> = s.lowercase().split(wordSplit).filter { it.isNotEmpty() }

    /** 2 = strong one-time-code context, 1 = weak, 0 = none. */
    fun contextStrength(all: String): Int {
        val text = shareBoilerplate.replace(all, " ")
        val lower = text.lowercase()
        val words = letters(text)
        // "pin code 560034" / "pincode 560034" is a 6-digit postal code, not a PIN.
        val postal = Regex("(?i)pin\\s*code[^\\p{Nd}]{0,12}\\p{Nd}{6}(?!\\p{Nd})").containsMatchIn(text)
        val strongWord = words.withIndex().any { (i, w) ->
            when {
                w == "pin" && words.getOrNull(i + 1) == "code" -> !postal
                w in STRONG_WORDS -> true
                w.startsWith("otp") || w.endsWith("otp") -> true
                // "your code", "code is …", "code: …" — unless it is a labelled non-secret code
                w == "code" && words.getOrNull(i - 1) !in NON_SECRET_CODE ->
                    words.getOrNull(i - 1) == "your" || words.getOrNull(i + 1) == "is" || lower.contains("code:")
                else -> false
            }
        }
        val weakWord = words.withIndex().any { (i, w) ->
            w in WEAK_WORDS && !((w == "code" || w == "codes") && words.getOrNull(i - 1) in NON_SECRET_CODE)
        }
        return when {
            strongWord || STRONG_PHRASES.any { lower.contains(it) } -> 2
            weakWord || WEAK_PHRASES.any { lower.contains(it) } -> 1
            else -> 0
        }
    }

    fun isOneTimeCode(title: String, text: String): Boolean {
        val strength = contextStrength("$title $text")
        return strength > 0 && maskCodes(text, strength) != text
    }

    /** A whitespace-delimited token split into leading punctuation, core and trailing punctuation. */
    private class Tok(val raw: String) {
        val lead: String
        val core: String
        val trail: String
        init {
            var s = 0
            var e = raw.length
            while (s < e && !raw[s].isLetterOrDigit() && raw[s] != '₹' && raw[s] != '$' && raw[s] != '€') s++
            while (e > s && !raw[e - 1].isLetterOrDigit()) e--
            lead = raw.substring(0, s); core = raw.substring(s, e); trail = raw.substring(e)
        }
        val digits: Int get() = core.count { it.isDigit() }
        val pureDigits: Boolean get() = core.isNotEmpty() && core.all { it.isDigit() }
        /** Digits joined only by code separators: 482-913, 48.29.13, 482–913. */
        val groupedDigits: Boolean get() = digits > 0 && core.all { it.isDigit() || it in "-.–—/" } &&
            core.first().isDigit() && core.last().isDigit()
        val lowerCore: String get() = core.lowercase()
        val label: String get() = raw.lowercase().trim('(', ')', '.', ':', ',', ';', '-')
        fun masked(): String = lead + MASK + trail

        /**
         * Mask only what is code inside the token. An all-capital / digit code (AB12CD, G-482913)
         * is masked whole; a token that glues a code to ordinary lowercase words
         * ("is:482913.Do", "482913is", "no.482913") keeps its words and loses only the digits.
         */
        fun maskedDigits(): String {
            if (core.none { it.isLowerCase() }) return masked()
            val out = StringBuilder(lead)
            var i = 0
            while (i < core.length) {
                if (core[i].isDigit()) {
                    while (i < core.length && (core[i].isDigit() || (core[i] in "-.–—/ " && core.getOrNull(i + 1)?.isDigit() == true))) i++
                    out.append(MASK)
                } else { out.append(core[i]); i++ }
            }
            return out.append(trail).toString()
        }
    }

    private fun tokens(value: String): Pair<List<String>, List<Tok>> {
        // Keep the exact whitespace so unmasked text is returned byte-for-byte.
        val gaps = mutableListOf<String>()
        val toks = mutableListOf<Tok>()
        var i = 0
        val gap = StringBuilder()
        while (i < value.length) {
            if (value[i].isWhitespace()) { gap.append(value[i]); i++; continue }
            var j = i
            while (j < value.length && !value[j].isWhitespace()) j++
            gaps += gap.toString(); gap.setLength(0)
            toks += Tok(value.substring(i, j)); i = j
        }
        gaps += gap.toString()
        return gaps to toks
    }

    /** mask: index → true (whole token) / false (digits only). */
    private fun rebuild(gaps: List<String>, toks: List<Tok>, mask: Map<Int, Boolean>): String = buildString {
        for (k in toks.indices) {
            append(gaps[k])
            append(when (mask[k]) { true -> toks[k].masked(); false -> toks[k].maskedDigits(); null -> toks[k].raw })
        }
        append(gaps.last())
    }

    private fun isCurrencyWord(t: Tok?): Boolean =
        t != null && (t.lowerCore in CURRENCY_WORDS || t.raw.lowercase().trimEnd('.', ':') in CURRENCY_WORDS)

    private fun isCurrencyAmount(toks: List<Tok>, k: Int): Boolean {
        val t = toks[k]
        val c = t.lowerCore
        if (c.startsWith("₹") || c.startsWith("$") || c.startsWith("€")) return true
        if ((c.startsWith("rs") || c.startsWith("inr")) && c.dropWhile { it.isLetter() || it == '.' }.firstOrNull()?.isDigit() == true) return true
        if (t.lead.endsWith("₹") || t.lead.endsWith("$")) return true
        if (!isCurrencyWord(toks.getOrNull(k - 1))) return false
        // "500 INR. 482913 is your OTP": the currency word belongs to the number BEFORE it.
        val before = toks.getOrNull(k - 2)
        return !(before != null && before.digits > 0 && !isCurrencyWord(toks.getOrNull(k - 3)))
    }

    private val CODE_TRIGGERS = setOf("otp", "code", "password", "passcode", "pin", "mpin", "tpin", "token", "key")
    private val CODE_LINKS = setOf("is", "", "are", "as")

    private fun codeMaskIndexes(toks: List<Tok>, strength: Int): Map<Int, Boolean> {
        if (strength == 0) return emptyMap()
        val mask = mutableMapOf<Int, Boolean>()
        if (strength == 2) {
            for ((k, t) in toks.withIndex()) {
                if (t.digits > 0) { if (!isCurrencyAmount(toks, k)) mask[k] = false; continue }
                // Letter-only codes ("Your code is ABCDEF", "OTP: ABC-DEF"): only the token that
                // directly follows a code word (optionally via "is"), never capitals elsewhere.
                val prev = toks.getOrNull(k - 1); val prev2 = toks.getOrNull(k - 2)
                val afterTrigger = (prev != null && prev.lowerCore in CODE_TRIGGERS) ||
                    (prev != null && prev.lowerCore in CODE_LINKS && prev2 != null && prev2.lowerCore in CODE_TRIGGERS)
                if (afterTrigger && t.core.length in 4..12 && t.core.any { it.isLetter() } &&
                    t.core.all { it.isUpperCase() || it == '-' }) mask[k] = true
            }
            return mask
        }
        // WEAK: only code-shaped tokens — 4..8 digits in one token, or split across neighbours.
        var k = 0
        while (k < toks.size) {
            val t = toks[k]
            if (!(t.pureDigits || t.groupedDigits) || isCurrencyAmount(toks, k)) { k++; continue }
            var end = k
            var total = t.digits
            // "482 913", "48 29 13", "4 8 2 9 1 3": short digit groups that follow each other
            while (toks.getOrNull(end + 1)?.let { it.pureDigits && it.digits <= 4 && toks[end].digits <= 4 && toks[end].trail.isEmpty() } == true &&
                total + toks[end + 1].digits <= 8) { end++; total += toks[end].digits }
            if (total in 4..8) for (m in k..end) mask[m] = true
            k = end + 1
        }
        return mask
    }

    fun maskCodes(value: String, strength: Int): String {
        val (gaps, toks) = tokens(value)
        val mask = codeMaskIndexes(toks, strength)
        return if (mask.isEmpty()) value else rebuild(gaps, toks, mask)
    }

    private fun isMaskedForm(raw: String): Boolean {
        // XX4821, X4821, *4821, **-4821, …4821, ...4821 (optionally wrapped in brackets/punctuation)
        val s = raw.trim('(', ')', '[', ']', ',', ';', ':', '\'', '"')
        var i = 0
        while (i < s.length && (s[i] == 'x' || s[i] == 'X' || s[i] == '*' || s[i] == '•' || s[i] == '.' || s[i] == '…')) i++
        if (i == 0) return false
        if (i < s.length && s[i] == '-') i++
        val rest = s.substring(i).trimEnd('.', ',')
        return rest.length >= 3 && rest.all { it.isDigit() }
    }

    private fun identifierMaskIndexes(toks: List<Tok>): Map<Int, Boolean> {
        val mask = mutableMapOf<Int, Boolean>()
        val hasLabel = toks.any { it.lowerCore in ID_LABELS || it.label in ID_LABELS || gluedLabel.matches(it.core) }
        for ((k, t) in toks.withIndex()) {
            if (isMaskedForm(t.raw)) mask[k] = true
            // a label glued to its number: "A/c:50100123456789", "Card:4111…", "A/cX4821"
            if (gluedLabel.matches(t.core)) mask[k] = false
            // any 13–19 digit number is a card/account/reference, never a phone number
            if (t.pureDigits && t.digits in 13..19) mask[k] = true
            // in a message that names an account/card, a bare 9–12 digit number is its number
            if (hasLabel && t.pureDigits && t.digits in 9..12 && !isCurrencyAmount(toks, k)) mask[k] = true
            if (t.lowerCore in ID_LABELS || t.label in ID_LABELS) {
                var j = k + 1
                while (j < toks.size && j <= k + 5) {
                    val n = toks[j]
                    if (n.digits >= 4 && !isCurrencyAmount(toks, j)) {
                        mask[j] = true
                        // "A/c 123456 78901": the number continues in the next digit groups
                        var m = j + 1
                        while (toks.getOrNull(m)?.pureDigits == true && toks[m - 1].trail.isEmpty()) { mask[m] = true; m++ }
                        break
                    }
                    // "last 4 digits 4821": the count itself is a filler
                    val filler = n.lowerCore in ID_FILLERS || n.label in ID_FILLERS || (n.pureDigits && n.digits == 1)
                    if (!filler) break
                    j++
                }
            }
        }
        // grouped numbers: card (13–19 digits over several groups) or 4-4-4 (Aadhaar)
        var k = 0
        while (k < toks.size) {
            if (!(toks[k].pureDigits || toks[k].groupedDigits)) { k++; continue }
            var end = k
            var total = toks[k].digits
            while (toks.getOrNull(end + 1)?.pureDigits == true && toks[end].trail.isEmpty() && total + toks[end + 1].digits <= 19) {
                end++; total += toks[end].digits
            }
            val card = total in 13..19 && (end > k || toks[k].groupedDigits)
            val fourFourFour = total == 12 && end - k == 2 && (k..end).all { toks[it].digits == 4 }
            if (card || fourFourFour) for (m in k..end) mask[m] = true
            k = end + 1
        }
        return mask
    }

    fun maskIdentifiers(value: String): String {
        val (gaps, toks) = tokens(value)
        val mask = identifierMaskIndexes(toks)
        return if (mask.isEmpty()) value else rebuild(gaps, toks, mask)
    }

    private fun maskLongRuns(value: String): String {
        val (gaps, toks) = tokens(value)
        val mask = mutableMapOf<Int, Boolean>()
        for ((k, t) in toks.withIndex()) {
            var run = 0
            var longest = 0
            for (ch in t.core) { if (ch.isDigit()) { run++; if (run > longest) longest = run } else run = 0 }
            if (longest >= 6 && !isCurrencyAmount(toks, k) && !decimalAmount.matches(t.core)) mask[k] = false
        }
        return if (mask.isEmpty()) value else rebuild(gaps, toks, mask)
    }

    fun redact(packageName: String, appLabel: String, title: String, text: String): Redacted {
        var t = title
        var x = text
        val reasons = mutableListOf<String>()
        val strength = contextStrength("$title $text")
        // The title is the SENDER line. It is code-masked only when the title itself reads as
        // a code message; otherwise an unsaved number ("+91 98765 43210") must stay readable.
        val codeT = maskCodes(t, contextStrength(title)); val codeX = maskCodes(x, strength)
        if (codeT != t || codeX != x) { t = codeT; x = codeX; reasons += "otp" }
        val idT = maskIdentifiers(t); val idX = maskIdentifiers(x)
        if (idT != t || idX != x) { t = idT; x = idX; reasons += "identifier" }
        if (com.unoone.agent.safety.FinanceApps.isFinancial(packageName, appLabel)) {
            val fT = maskLongRuns(t); val fX = maskLongRuns(x)
            if (fT != t || fX != x) { t = fT; x = fX; reasons += "finance" }
        }
        return Redacted(t, x, reasons.joinToString("+").ifEmpty { null })
    }
}

/**
 * Round 1 (2026-11-16): text extraction for bundled notifications. Gmail and WhatsApp
 * post MessagingStyle / InboxStyle notifications whose EXTRA_TITLE / EXTRA_TEXT can be
 * blank; the old capture dropped those rows entirely (plan P46 §3 H6). Order of
 * preference keeps the old behaviour whenever the plain extras are present.
 * Never invents: every returned character came from the notification's own extras.
 */
object NotificationTextExtractor {
    data class Extracted(val title: String, val text: String)

    /**
     * [isGroupSummary] = the notification carries FLAG_GROUP_SUMMARY. A summary whose plain
     * extras are blank stays dropped exactly as before this change — its children carry the
     * real messages, and reading the summary's fallback extras would store duplicates.
     * (Which Gmail notification is the blank one is a device-verification item.)
     */
    fun extract(extras: android.os.Bundle, isGroupSummary: Boolean): Extracted {
        val plain = Extracted(
            extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty().take(160),
            extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty().take(300))
        return if (isGroupSummary) plain else extract(extras)
    }

    fun extract(extras: android.os.Bundle): Extracted {
        fun cs(key: String): String = extras.getCharSequence(key)?.toString()?.trim().orEmpty()
        var title = cs(android.app.Notification.EXTRA_TITLE)
            .ifBlank { cs(android.app.Notification.EXTRA_CONVERSATION_TITLE) }
            .ifBlank { cs(android.app.Notification.EXTRA_TITLE_BIG) }
        var text = cs(android.app.Notification.EXTRA_TEXT)
            .ifBlank { cs(android.app.Notification.EXTRA_BIG_TEXT) }
        if (text.isBlank()) {
            text = extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES)
                ?.lastOrNull { !it.isNullOrBlank() }?.toString()?.trim().orEmpty()
        }
        if (text.isBlank() || title.isBlank()) {
            @Suppress("DEPRECATION")
            val last = (extras.getParcelableArray(android.app.Notification.EXTRA_MESSAGES)
                ?.lastOrNull { it is android.os.Bundle && !it.getCharSequence("text").isNullOrBlank() }
                as? android.os.Bundle)
            if (last != null) {
                if (text.isBlank()) text = last.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (title.isBlank()) title = last.getCharSequence("sender")?.toString()?.trim().orEmpty()
            }
        }
        return Extracted(title.take(160), text.take(300))
    }
}
