package com.unoone.agent.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2026-12-19 owner mandate (say-same chain): accents and homophones must not break app
 *  resolution. Written from real user speech — how people actually say app names. */
class SaySameResolutionTest {
    private val apps = listOf(
        SpokenCommand.App("com.whatsapp", "WhatsApp"),
        SpokenCommand.App("com.instagram.android", "Instagram"),
        SpokenCommand.App("com.android.chrome", "Chrome"),
        SpokenCommand.App("com.android.vending", "Play Store"),
        SpokenCommand.App("com.miui.gallery", "Gallery"),
        SpokenCommand.App("com.google.android.apps.maps", "Maps"),
        SpokenCommand.App("com.xiaomi.calendar", "Calendar"),
        SpokenCommand.App("com.whats_tool.app", "WhatsTool"))

    private fun one(name: String) = (SpokenCommand.find(name, apps) as? SpokenCommand.Found.One)?.app

    @Test fun `homophones of whatsapp all mean whatsapp`() {
        // Real recogniser outputs for "open WhatsApp": "whats up", "whatsap", "watsapp".
        assertEquals("com.whatsapp", one("whats up")?.packageName)
        assertEquals("com.whatsapp", one("whatsap")?.packageName)
        assertEquals("com.whatsapp", one("watsapp")?.packageName)
        assertEquals("com.whatsapp", one("whatsapp")?.packageName)
        assertEquals("com.whatsapp", one("What's App")?.packageName)
    }

    @Test fun `casual short names resolve`() {
        assertEquals("com.instagram.android", one("insta")?.packageName)
        assertEquals("com.instagram.android", one("instagram")?.packageName)
        assertEquals("com.google.android.apps.maps", one("maps")?.packageName)
    }

    @Test fun `loose fit never silently picks between two real candidates`() {
        // "whatsapp" vs "WhatsTool": loose shape differs (tool adds letters) — WhatsApp stays the
        // unique fit. But a hypothetical second identical-shape app must NOT be auto-picked.
        val two = apps + SpokenCommand.App("com.other.whtsp", "Whtsp")
        val found = SpokenCommand.find("whats up", two)
        assertTrue("two identical loose shapes must not auto-resolve",
            found is SpokenCommand.Found.Several || found is SpokenCommand.Found.None)
    }

    @Test fun `unrelated names never cross match`() {
        assertEquals(null, one("lunch"))
        assertEquals(null, one("weather"))
        assertEquals(null, one("maps pro premium"))
    }

    @Test fun `prefix tier resolves accent-truncated names to the closest real app`() {
        // 2026-12-20 live failure: "whatsop" (accent-mangled "whatsapp") failed containment but
        // prefix-matches "WhatsApp Business"'s loose key — the closest installed app launches.
        val installed = listOf(
            SpokenCommand.App("com.whatsapp.w4b", "WhatsApp Business"),
            SpokenCommand.App("com.whatsapp", "WhatsApp"))
        val found = SpokenCommand.find("whatsop", installed)
        assertTrue(found is SpokenCommand.Found.One)
    }

    @Test fun `device-real WA Business activity label resolves via the application-label row`() {
        // 2026-12-20 device-proven (aapt on the pulled base.apk): com.whatsapp.Main's launcher
        // label is "WA Business" while the application label is "WhatsApp Business" — owners say
        // the latter. SpokenCommand alone cannot bridge that (wbsns vs whtsp); the registry runs
        // the say-same chain over BOTH name rows, so the application-label row must resolve
        // exactly what the activity-label row cannot.
        val activityRow = listOf(SpokenCommand.App("com.whatsapp.w4b", "WA Business"))
        val applicationRow = listOf(SpokenCommand.App("com.whatsapp.w4b", "WhatsApp Business"))
        // The spoken-name asks the activity row alone cannot bridge ("whatsapp" already works
        // through the known package map, so it is not in this set).
        for (want in listOf("whatsop", "whatsapp business")) {
            assertTrue("activity row alone fails for [$want]",
                SpokenCommand.find(want, activityRow) == SpokenCommand.Found.None)
        }
        for (want in listOf("whatsop", "whatsapp", "whatsapp business")) {
            val resolved = SpokenCommand.find(want, applicationRow) as? SpokenCommand.Found.One
            assertEquals("application row resolves [$want]", "com.whatsapp.w4b", resolved?.app?.packageName)
        }
    }

    @Test fun `looseKey collapses vowels and repeated letters`() {
        assertEquals(SpokenCommand.looseKey("whatsapp"), SpokenCommand.looseKey("whats up"))
        assertEquals(SpokenCommand.looseKey("instagram"), SpokenCommand.looseKey("instgram"))
        assertEquals("whtsp", SpokenCommand.looseKey("whatsop"))
    }
}
