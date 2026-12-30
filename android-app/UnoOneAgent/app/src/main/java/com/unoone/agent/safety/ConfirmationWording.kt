package com.unoone.agent.safety

import com.unoone.agent.core.model.RiskLevel

/**
 * What the owner reads before approving an action (2026-11-16 user-journey test). The old
 * prompts showed internal tool names — "Confirm: Execute open_calendar_insert?", "SECURITY
 * CHECK: This action (send_whatsapp) is sensitive." — which tell a person nothing about what
 * will happen. Pure and JVM-tested.
 *
 * CONTRACT (unchanged): a STRONG_CONFIRM message MUST start with [STRONG_PREFIX]. The voice
 * confirmation gate and the confirmation dialog both read that prefix to demand the stronger,
 * explicit approval. The two special-cased messages (delete ALL notes, plaintext export) used
 * to omit it, so the most destructive actions got the WEAKER dialog; they now carry it too.
 */
object ConfirmationWording {
    const val STRONG_PREFIX = "SECURITY CHECK: "
    const val CONFIRM_PREFIX = "Confirm: "

    private val plain: Map<String, String> = mapOf(
        "open_calendar_insert" to "Open your calendar with this event filled in? You review and save it there.",
        "create_calendar_event" to "Add this event to your calendar?",
        "open_url" to "Open this web page?",
        "open_dialer" to "Open the dialer with this number? UnoOne does not place the call.",
        "share_text" to "Open the share sheet with this text? You choose where it goes.",
        "open_camera" to "Open the camera?",
        "create_skill" to "Save this as a new skill? It stays off until you enable it.",
        "voice_recording" to "Record audio from the microphone now?",
        "click" to "Let UnoOne tap this on the screen?",
        "long_press" to "Let UnoOne long-press this on the screen?",
        "type" to "Let UnoOne type this on the screen?",
        "click_accessibility_node" to "Let UnoOne tap this on the screen?",
        "long_press_accessibility_node" to "Let UnoOne long-press this on the screen?",
        "type_into_accessibility_node" to "Let UnoOne type this on the screen?",
        "find_and_click" to "Let UnoOne find and tap this on the screen?",
        "fill" to "Let UnoOne fill in this field on the screen?",
        "system_control" to "Let UnoOne control the screen for this step?",
        "read_screen" to "Read what is on your screen now? It can include private content.",
        "ocr_screen" to "Read the text on your screen now? It can include private content.",
        "describe_scene" to "Capture and describe what is on your screen now? It can include private content.",
        "draft_email" to "Prepare this email as a draft? Nothing is sent — you review it and send it yourself.",
        "send_whatsapp" to "Prepare this WhatsApp message as a draft? Nothing is sent — you review it and press send yourself.",
        "draft_whatsapp_message" to "Prepare this WhatsApp message as a draft? Nothing is sent — you review it and press send yourself.",
        "send_prepared_whatsapp" to "Open WhatsApp with the prepared draft? You press send yourself.",
        "delete_notes" to "Delete the notes that match this search? This cannot be undone.",
        "delete_all_notes" to "Delete ALL notes? This is not a scoped search. Confirm only if you intend to delete every note.",
        "export_data" to "Create a PLAINTEXT JSON copy of notes, skills, memories and recent action logs in internal temporary staging? This copy is not vault-encrypted, may be removed by Android, and is not yet shared or saved to a destination you choose.",
    )

    fun message(tool: String, riskLevel: RiskLevel): String {
        val body = plain[tool]
        return when (riskLevel) {
            RiskLevel.STRONG_CONFIRM -> STRONG_PREFIX + (body ?: "This action ($tool) is sensitive. Confirm?")
            RiskLevel.CONFIRM -> CONFIRM_PREFIX + (body ?: "Execute $tool?")
            else -> "Confirm?"
        }
    }
}
