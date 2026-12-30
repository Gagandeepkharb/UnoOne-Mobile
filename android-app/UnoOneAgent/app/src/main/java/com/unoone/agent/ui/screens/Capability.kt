package com.unoone.agent.ui.screens

/**
 * Eyes-free (WS5) main-page capability surface. The large, TalkBack-labeled actions a low-vision user
 * reaches in one tap from the top of the Agent screen. [handler] is the routing each capability maps
 * to — pure data, JVM-tested in [CapabilityTest]; the Compose buttons in `AgentScreen` invoke these
 * handlers (start listening, read text with the camera, read the screen).
 *
 * READ_SCREEN routes through the always-available `read_screen` (Accessibility) tool, which the
 * B1 system-permission deep-link + B2 VOICE narration make speak its result end-to-end.
 */
enum class Capability(val label: String, val talkBackLabel: String, val handler: CapabilityHandler) {
    LISTEN(
        label = "Listen",
        talkBackLabel = "Listen. Tap, then speak your command.",
        handler = CapabilityHandler.START_LISTENING
    ),
    CAMERA_READ(
        label = "Read text",
        talkBackLabel = "Read text. Points the camera at printed text and reads it aloud.",
        handler = CapabilityHandler.OPEN_CAMERA_READ
    ),
    READ_SCREEN(
        label = "Read screen",
        talkBackLabel = "Read screen. Reads the words on the current screen aloud. On this phone only; nothing is saved or sent.",
        handler = CapabilityHandler.READ_SCREEN
    ),
}

/** The handler each [Capability] routes to when tapped. */
enum class CapabilityHandler { START_LISTENING, OPEN_CAMERA_READ, READ_SCREEN }
