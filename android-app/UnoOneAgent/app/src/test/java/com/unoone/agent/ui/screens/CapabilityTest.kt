package com.unoone.agent.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM test for [Capability] — the eyes-free main-page capability routing. Pure data; verifies each
 * large button maps to the correct handler and carries a non-blank TalkBack label (the live tap +
 * TalkBack announcement are device-time gates, not JVM-assertable).
 */
class CapabilityTest {

    @Test
    fun everyCapabilityHasATalkBackLabel() {
        for (cap in Capability.entries) {
            assertTrue(
                "${cap.label} must have a non-blank TalkBack label for eyes-free use",
                cap.talkBackLabel.isNotBlank()
            )
            assertTrue(
                "${cap.label} must have a non-blank short label",
                cap.label.isNotBlank()
            )
        }
    }

    @Test
    fun listenRoutesToStartListening() {
        assertEquals(CapabilityHandler.START_LISTENING, Capability.LISTEN.handler)
    }

    @Test
    fun cameraReadRoutesToOpenCameraRead() {
        assertEquals(CapabilityHandler.OPEN_CAMERA_READ, Capability.CAMERA_READ.handler)
    }

    @Test
    fun readScreenRoutesToReadScreenHandler() {
        assertEquals(CapabilityHandler.READ_SCREEN, Capability.READ_SCREEN.handler)
    }

    @Test
    fun threeCapabilitiesPresentAfterSecureBrowserRemoval() {
        // The eyes-free surface exposes exactly these primary actions (Secure Browser removed 2026-12-19).
        assertEquals(3, Capability.entries.size)
        assertTrue(Capability.entries.size == CapabilityHandler.entries.size)
    }
}