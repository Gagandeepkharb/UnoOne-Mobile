package com.unoone.agent.phonecontrol

object ScreenAccess {
    const val DISCONNECTED = "UnoOne Accessibility is disconnected. Open Accessibility settings and turn UnoOne back on."
    const val OPEN_SETTINGS = "Open accessibility settings"
    const val OTHER_APP = "Another app came to the front, so UnoOne did not press Send. Check your WhatsApp draft."
    const val UNVERIFIED = "I couldn't verify the self chat, draft or Send action. Check WhatsApp before retrying."
    val messages = setOf(DISCONNECTED, OTHER_APP, UNVERIFIED)

    fun refusal(otherApp: Boolean, connected: Boolean) = when {
        otherApp -> OTHER_APP
        !connected -> DISCONNECTED
        else -> UNVERIFIED
    }
}
