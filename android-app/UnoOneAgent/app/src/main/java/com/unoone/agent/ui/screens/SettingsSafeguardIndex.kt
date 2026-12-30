package com.unoone.agent.ui.screens

/**
 * 2026-11-15 owner D1 ("safeguard controls visible and organized in the side panel / Settings"):
 * the single home-map of every safeguard control. SettingsScreen renders these titles and
 * one-line captions verbatim; side-panel rows and Settings rows deep-link to the SAME control,
 * never a duplicate toggle. Each item names exactly one setting; a test pins the inventory
 * (no duplicate names, all groups non-empty, the known safeguard set covered) so a control
 * cannot silently lose its only home.
 */
object SettingsSafeguardIndex {
    data class Item(val title: String, val caption: String)
    data class Group(val name: String, val items: List<Item>)

    // Safety & approvals ---------------------------------------------------
    val safetyLevel = Item(
        "Safety level",
        "Judge on by default · sensitive actions confirm in chat · payments, credentials and installs stay blocked"
    )
    val auditLog = Item("Audit log", "Elevated-risk actions, receipt by receipt")

    // Security & vault -----------------------------------------------------
    val vault = Item(
        "Local file vault",
        "This phone's own encrypted vault · opens and locks with the phone's screen lock · no UnoOne password"
    )

    // Permissions & apps ---------------------------------------------------
    val yourApps = Item(
        "Your apps",
        "Per-app read / read+write · money apps stay read-only · sign-in always stays in each app"
    )
    val startOnBoot = Item(
        "Start on boot (opt-in)",
        "Requests voice startup on boot · Android may refuse; this never bypasses phone privacy"
    )

    // Privacy & online services -------------------------------------------
    val privacySettings = Item(
        "Privacy Settings",
        "Optional online tools, all OFF by default · offline features always work"
    )

    // Appearance & voice ---------------------------------------------------
    val darkMode = Item("Dark mode", "Applies immediately, on this device only")
    val replyVoice = Item(
        "Reply voice",
        "Language of replies and speech · input recognizes English and Hindi automatically"
    )

    // Data & backup --------------------------------------------------------
    val storage = Item(
        "Local data",
        "All data stays on this phone · clearing and exporting logs is done here, by you"
    )

    val groups = listOf(
        Group("Safety & approvals", listOf(safetyLevel, auditLog)),
        Group("Security & vault", listOf(vault)),
        Group("Permissions & apps", listOf(yourApps, startOnBoot)),
        Group("Privacy & online services", listOf(privacySettings)),
        Group("Appearance & voice", listOf(darkMode, replyVoice)),
        Group("Data & backup", listOf(storage))
    )

    val allItems: List<Item> = groups.flatMap { it.items }
}
