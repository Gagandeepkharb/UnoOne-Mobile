package com.unoone.agent.privacy

import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.notifications.AppGrantPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Offline-only switch and per-app access enforced at capture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineOnlyTest {
    @Test fun `only a whole sentence about the switch matches`() {
        for (s in listOf("go offline", "go offline only", "Offline only on", "offline mode on", "ok go offline", "go offline please", "UnoOne, go offline", "offline ho jao", "go off line only", "go off line", "turn on offline only mode", "stay offline", "don't go online",
            "stop web lookups", "block web access", "sirf offline")) assertEquals(s, OfflineOnly.Ask.TURN_ON, OfflineOnly.match(s))
        for (s in listOf("turn off offline only", "offline only off", "turn offline only off", "go back online", "yes allow web lookups", "allow web lookups", "enable web search", "go online", "leave offline mode"))
            assertEquals(s, OfflineOnly.Ask.TURN_OFF, OfflineOnly.match(s))
        for (s in listOf("are you online?", "are you offline", "is offline only on", "offline only", "Offline only?", "Go online?", "stay offline?", "allow web search?", "does anything leave this phone?", "what leaves my phone"))
            assertEquals(s, OfflineOnly.Ask.STATUS, OfflineOnly.match(s))
        for (s in listOf("search the web for offline maps", "what does offline only mean", "is my bank online", "go online and book a ticket",
            "turn off the wifi", "download this for offline use", "offline", "", "x".repeat(100)))
            assertNull(s, OfflineOnly.match(s))
    }

    @Test fun `the switch is off by default, persists, and its words are true`() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        assertFalse(OfflineOnly.isOn(context))
        OfflineOnly.set(context, true); assertTrue(OfflineOnly.isOn(context))
        assertEquals("Offline only is on. I will not go online for anything, and nothing leaves this phone.", OfflineOnly.reply(OfflineOnly.Ask.TURN_ON, true))
        assertTrue(OfflineOnly.blocked("web search").startsWith("Offline only is on, so I did not look that up — nothing left this phone."))
        OfflineOnly.set(context, false); assertFalse(OfflineOnly.isOn(context))
        assertTrue(OfflineOnly.reply(OfflineOnly.Ask.STATUS, false).contains("What goes out is only what a web lookup or a web page you ask me to open needs"))
        assertEquals(setOf("web_search", "web_research", "open_url", "open_url"), OfflineOnly.ONLINE_TOOLS)
        assertEquals("🌐 Online lookup: Google Search in Chrome. Search terms or feed settings and network metadata may be shared.", OfflineOnly.onlineNotice(OfflineOnly.SEARCH_PROVIDER))
    }

    @Test fun `per-app access - everything until the owner chooses, then only the chosen apps`() {
        val none = AppGrantPolicy.chosen(mapOf("access:com.whatsapp" to "none", "other" to "read", "access:x" to 5))
        assertTrue(none.isEmpty()); assertTrue(AppGrantPolicy.mayCapture("com.any.app", none))
        assertTrue(AppGrantPolicy.statusLine(none).startsWith("Reading notifications from every app, because no app is set to Read"))
        val some = AppGrantPolicy.chosen(mapOf("access:com.whatsapp" to "read", "access:com.google.android.gm" to "rw", "access:com.game" to "none"))
        assertEquals(mapOf("com.whatsapp" to "read", "com.google.android.gm" to "rw"), some)
        assertTrue(AppGrantPolicy.mayCapture("com.whatsapp", some)); assertTrue(AppGrantPolicy.mayCapture("com.google.android.gm", some))
        assertFalse(AppGrantPolicy.mayCapture("com.game", some)); assertFalse(AppGrantPolicy.mayCapture("com.never.seen", some))
        assertTrue(AppGrantPolicy.statusLine(some).startsWith("Reading new notifications only from the 2 apps you set to Read in Your apps."))
        // review 7: values are trimmed, an empty package is ignored, WhatsApp Business follows WhatsApp
        assertEquals(mapOf("com.whatsapp" to "read"), AppGrantPolicy.chosen(mapOf("access:com.whatsapp" to " Read ", "access:" to "read")))
        assertTrue(AppGrantPolicy.mayCapture("com.whatsapp.w4b", mapOf("com.whatsapp" to "read")))
    }
}
