// UnoOne Mobile public edition. Modified for source publication. See root NOTICE.md.
package com.unoone.agent.accessibilitycontrol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfRecipientTest {
    private val number = "9015823397"
    private val msg = "test message from beta"

    private fun match(title: String?, subtitle: String?, actual: String? = msg,
                      pkg: String = "com.whatsapp.w4b") =
        SelfRecipient.matchesWindow(pkg, number, title, subtitle, msg, actual)

    @Test fun `whatsapp names the self chat after the profile, not the number`() {
        // Observed on the device 2026-12-27.
        assertTrue(match("Demo User Director (You)", "Message yourself"))
        assertTrue(match("Abhi (You)", "Message yourself"))
    }

    @Test fun `a number title is equally proof of the self chat`() {
        assertTrue(match("9015823397", "Message yourself"))
        assertTrue(match("90158 23397", "Message yourself")) // same digits, formatted
    }

    @Test fun `a different number in the title is not the approved recipient`() {
        // Country-code-prefixed digits are a different normalized value; only exact approved
        // equality counts, so this must not pass on the title alone.
        assertFalse(match("+91 90158 23397", "Message yourself"))
    }

    @Test fun `another contact never matches`() {
        assertFalse(match("Abhi", "online"))
        assertFalse(match("Abhi", "Message yourself"))       // no (You) marker
        assertFalse(match("Demo User Director (You)", "online"))
    }

    @Test fun `the composer must hold exactly the prepared text`() {
        assertFalse(match("Demo User Director (You)", "Message yourself", actual = ""))
        assertFalse(match("Demo User Director (You)", "Message yourself", actual = "something else"))
    }

    @Test fun `only whatsapp packages qualify`() {
        assertFalse(match("Demo User Director (You)", "Message yourself", pkg = "com.example.fake"))
        assertTrue(match("Demo User Director (You)", "Message yourself", pkg = "com.whatsapp"))
    }
}
