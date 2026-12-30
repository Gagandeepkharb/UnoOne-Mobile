// UnoOne Mobile public edition. Modified for source publication. See root NOTICE.md.
package com.unoone.agent.accessibilitycontrol

/** Never extract digits from free text, names, extensions, URLs or multiple recipients. */
object SelfRecipient {
    private val formatted = Regex("""\+?[1-9](?:[ -]?[0-9]|[ -]?\([0-9]+\))*""")

    fun normalize(value: String): String? {
        val raw = value.trim(' ')
        if (raw.length !in 10..32 || !formatted.matches(raw)) return null
        return raw.filter { it in '0'..'9' }.takeIf { it.length in 10..15 }
    }

    fun approved(request: String, stored: String, approval: String?, enabled: Boolean): Boolean =
        enabled && approval != null && normalize(request) == approval && normalize(stored) == approval

    /** Require WhatsApp's own two self-chat markers plus the exact composer text.
     *  2026-12-27 device run: WhatsApp titles the self chat with the profile NAME plus " (You)"
     *  ("Demo User Director (You)"), never the number, so the old number-only title check
     *  could never pass and the self-send lane always reported "could not verify". */
    fun matchesWindow(pkg: String, number: String, title: String?, subtitle: String?, expected: String, actual: String?): Boolean {
        val supported = pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"
        val t = title?.trim().orEmpty()
        // "(You)" is WhatsApp's own marker of the owner's account; a title that IS the number is
        // the same proof when the locale shows the number instead of the profile name.
        val selfTitle = t.endsWith("(You)") ||
            (t.isNotEmpty() && normalize(t.removeSuffix(" (You)")) != null && normalize(t.removeSuffix(" (You)")) == number)
        return supported && subtitle?.trim() == "Message yourself" && selfTitle &&
            expected.isNotBlank() && actual == expected
    }
}
