package com.unoone.agent.phonecontrol

import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenAccessTest {
    @Test fun specificRefusalsRequireMatchingEvidence() {
        assertEquals("Another app came to the front, so UnoOne did not press Send. Check your WhatsApp draft.",
            ScreenAccess.refusal(true, true))
        assertEquals("UnoOne Accessibility is disconnected. Open Accessibility settings and turn UnoOne back on.",
            ScreenAccess.refusal(false, false))
        assertEquals("Open accessibility settings", ScreenAccess.OPEN_SETTINGS)
        assertEquals("I couldn't verify the self chat, draft or Send action. Check WhatsApp before retrying.",
            ScreenAccess.refusal(false, true))
    }
}
