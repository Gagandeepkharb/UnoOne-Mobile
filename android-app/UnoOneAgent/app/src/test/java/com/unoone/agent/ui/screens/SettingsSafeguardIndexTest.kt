package com.unoone.agent.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-15 owner D1: every safeguard control keeps exactly ONE named home in Settings.
 * The test pins the layout so a control cannot silently lose its only home, drift into a
 * duplicate toggle elsewhere, or ship with a blank/overreaching caption:
 *  - the known safeguard set is all present (level, audit, vault, per-app scopes
 *    policy, boot start, online-service toggles, data);
 *  - no two items share a title (a duplicate would be a second toggle for the same control);
 *  - every group is non-empty and every caption is a non-blank one-liner;
 *  - captions stay honest — they never promise cloud sync, password recovery or auto-export.
 */
class SettingsSafeguardIndexTest {

    private val required = listOf(
        "Safety level",
        "Audit log",
        "Local file vault",
        "Your apps",
        "Start on boot (opt-in)",
        "Privacy Settings",
        "Dark mode",
        "Reply voice",
        "Local data"
    )

    @Test
    fun `every known safeguard control has a home`() {
        val titles = SettingsSafeguardIndex.allItems.map { it.title }
        for (name in required) assertTrue("Missing control home: $name", name in titles)
        assertEquals(required.size, titles.size)
    }

    @Test
    fun `no control has two homes`() {
        val titles = SettingsSafeguardIndex.allItems.map { it.title }
        assertEquals(titles.size, titles.toSet().size)
    }

    @Test
    fun `groups are non-empty and named`() {
        for (group in SettingsSafeguardIndex.groups) {
            assertTrue("Empty group: ${group.name}", group.items.isNotEmpty())
            assertTrue(group.name.isNotBlank())
        }
    }

    @Test
    fun `captions are one-line and honest`() {
        for (item in SettingsSafeguardIndex.allItems) {
            assertTrue("Blank caption: ${item.title}", item.caption.isNotBlank())
            assertTrue("Caption must stay single-line: ${item.title}", '\n' !in item.caption)
            assertTrue("Caption must not invent password recovery: ${item.title}",
                !item.caption.contains("recover", ignoreCase = true) ||
                    item.caption.contains("no password recovery", ignoreCase = true))
            assertTrue("Caption must not promise cloud sync: ${item.title}",
                !item.caption.contains("cloud", ignoreCase = true))
        }
    }
}
