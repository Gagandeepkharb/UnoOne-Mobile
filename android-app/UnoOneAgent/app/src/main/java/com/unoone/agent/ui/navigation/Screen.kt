package com.unoone.agent.ui.navigation

sealed class Screen(val route: String, val label: String) {
    // Chat-first IA: "chat" is the app's start + main surface (the conversation IS the app).
    // The old "agent" route survives as the advanced documents-and-work panel, reachable from
    // the chat drawer until its lanes migrate behind the composer (Stage 5 deletes it).
    data object Chat : Screen("chat", "UnoOne")
    data object Agent : Screen("agent", "Work panel")
    data object ConnectedApps : Screen("connected-apps", "Connected apps")
    data object Organizer : Screen("organizer", "Organizer")
    data object Notes : Screen("notes", "Notes")
    data object Memory : Screen("memory", "Memory") // 2026-12-22: what UnoOne was told to remember
    data object Skills : Screen("skills", "Skills")
    data object Logs : Screen("logs", "Logs")
    data object Settings : Screen("settings", "Settings")
    data object PrivacySettings : Screen("privacy_settings", "Privacy")
    // Settings-only routes — not part of the bottom navigation.
    data object Models : Screen("models", "Models")
    data object LanguagePacks : Screen("language_packs", "On-device Languages")
    data object VoiceTest : Screen("voice_test", "Voice Test")
    data object Audit : Screen("audit", "Audit")
}
