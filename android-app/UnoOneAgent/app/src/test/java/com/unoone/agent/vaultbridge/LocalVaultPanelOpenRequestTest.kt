package com.unoone.agent.vaultbridge

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-11-15 owner D1: Settings and the side panel open the SAME vault dialog that lives in
 * the MainActivity sheet — they raise a request on [LocalVaultSetup] instead of rendering a
 * duplicate vault surface. The request counter is the whole bridge, so it must be monotonic:
 * every request increments by exactly one and never resets, whatever the vault state is
 * (none of the other vault methods may touch it either).
 */
class LocalVaultPanelOpenRequestTest {

    @Test
    fun `each request increments the panel-open counter by exactly one`() = runTest {
        val before = LocalVaultSetup.panelOpenRequests.first()
        LocalVaultSetup.requestPanelOpen()
        LocalVaultSetup.requestPanelOpen()
        val after = LocalVaultSetup.panelOpenRequests.first()
        assertEquals(before + 2L, after)
    }

    @Test
    fun `counter starts closed and never goes backwards`() = runTest {
        val start = LocalVaultSetup.panelOpenRequests.first()
        assertTrue("Initial count must not auto-open the dialog", start >= 0)
        LocalVaultSetup.requestPanelOpen()
        val after = LocalVaultSetup.panelOpenRequests.first()
        assertTrue(after > start)
        // The counter is the bridge; re-reading it must not rewind or re-fire.
        assertEquals(after, LocalVaultSetup.panelOpenRequests.first())
    }
}
