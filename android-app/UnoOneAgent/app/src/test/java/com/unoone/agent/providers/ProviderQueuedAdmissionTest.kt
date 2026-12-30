package com.unoone.agent.providers

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Actual ProviderService entry queued BEFORE read(), plus its actual adapter factory. No vault,
 * account, egress, or network is needed: a stale request must fail before even opening local state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ProviderQueuedAdmissionTest {
    private fun queued(stop: (ProviderService) -> Unit, operation: String = "SEARCH") = runTest {
        val previous = AgentRuntimeGate.isEnabled()
        AgentRuntimeGate.setEnabled(true)
        var adapters = 0
        var opens = 0
        var reservations = 0
        val service = ProviderService(ApplicationProvider.getApplicationContext<Context>()) { ticket ->
            adapters++
            GoogleHttpAdapter("no-live-token", "owner@example.test", READ_SCOPES.toSet(),
                authority = ticket, sessionEpoch = { 1L },
                egressAuthorization = { _, _, _ -> reservations++ },
                openConnection = { opens++; error("Transport must never open") })
        }
        try {
            val ticket = service.captureRequest() // native gesture, before coroutine scheduling
            val queue = CompletableDeferred<Unit>()
            val enteredQueue = CompletableDeferred<Unit>()
            val result = async {
                enteredQueue.complete(Unit); queue.await()
                runCatching { service.read(ticket, operation, "INBOX", "is:unread", "message1") }
            }
            runCurrent(); enteredQueue.await()
            stop(service)
            queue.complete(Unit); runCurrent()
            assertTrue(result.await().exceptionOrNull() is IllegalStateException)
            assertEquals(0, adapters)
            assertEquals(0, reservations)
            assertEquals(0, opens)
        } finally { service.stop(); AgentRuntimeGate.setEnabled(previous) }
    }
    @Test fun stopBeforeQueuedSearchEntryDoesNotMintAuthority() = queued({ it.stop() })
    @Test fun stopBeforeQueuedSelectedMessageEntryDoesNotRead() = queued({ it.stop() }, "MESSAGE")
    @Test fun onStopKeepingAuthorizationStillRevokesQueuedReads() = queued({ it.stop(keepAuthorization = true) })
    @Test fun disposeRevokesQueuedReads() = queued({ it.stop(keepAuthorization = false) })
    @Test fun globalStopBeforeServiceEntryDoesNotMintAuthority() = queued({ GlobalTaskCancellation.cancelAll() })

    @Test fun onlyNewGestureAfterStopMayReachAdapter() {
        val previous = AgentRuntimeGate.isEnabled()
        AgentRuntimeGate.setEnabled(true)
        var adapters = 0
        val service = ProviderService(ApplicationProvider.getApplicationContext<Context>()) {
            adapters++; error("Native entry reached; test deliberately has no provider")
        }
        try {
            val old = service.captureRequest()
            service.stop()
            runCatching { service.read(old, "LABELS") }
            assertEquals(0, adapters)
            runCatching { service.read(service.captureRequest(), "LABELS") }
            assertEquals(1, adapters)
        } finally { service.stop(); AgentRuntimeGate.setEnabled(previous) }
    }

    @Test fun stopDuringDurableReservationDoesNotOpenTransportAfterItReturns() {
        val previous = AgentRuntimeGate.isEnabled(); AgentRuntimeGate.setEnabled(true)
        var reservations = 0
        var opens = 0
        lateinit var service: ProviderService
        service = ProviderService(ApplicationProvider.getApplicationContext<Context>()) { ticket ->
            GoogleHttpAdapter("no-live-token", "owner@example.test", READ_SCOPES.toSet(),
                authority = ticket, sessionEpoch = { 1L },
                egressAuthorization = { _, _, _ -> reservations++; service.stop() },
                openConnection = { opens++; error("Stopped reservation must not open a transport") })
        }
        try {
            val result = runCatching { service.read(service.captureRequest(), "LABELS") }
            assertTrue(result.exceptionOrNull() is IllegalStateException)
            assertEquals(1, reservations) // conservative reservation remains; never replay/refund it
            assertEquals(0, opens)
        } finally { service.stop(); AgentRuntimeGate.setEnabled(previous) }
    }

}
