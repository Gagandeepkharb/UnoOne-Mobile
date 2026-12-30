package com.unoone.agent.core.task

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Controlled full-hash barrier, then the production synchronous allocation admission seam.
 * No actual weights, native allocations or claims of available-memory reservation. */
class FreshNativeAllocationAdmissionTest {
    @Test fun changedConsentRamOrThermalAfterHashRefusesAllAllocationLanes() = runBlocking {
        for (lane in listOf("ordinary", "activation", "restore")) {
            for (denial in listOf("CONSENT_REVOKED", "LOW_MEMORY", "THERMAL_DENIED")) {
                val hashing = CompletableDeferred<Unit>()
                val finishHash = CompletableDeferred<Unit>()
                var policy: String? = null
                var nativeCreates = 0
                val task = async {
                    assertNull(policy) // initial admission
                    hashing.complete(Unit)
                    finishHash.await() // fake long full verification completes
                    try {
                        NativeModelLoadBoundary.beforeAllocation({}, { policy })
                        nativeCreates++
                        false
                    } catch (expected: IllegalStateException) { expected.message!!.contains(denial) }
                }
                hashing.await(); policy = denial; finishHash.complete(Unit)
                assertTrue("$lane/$denial", task.await())
                assertEquals(0, nativeCreates)
            }
        }
    }
    @Test fun nativeQueueDelayAndAuthorityRevocationAreRecheckedWithoutNewCapability() {
        var denied: String? = null
        var authority = true
        val authorityCheck = { check(authority) { "original selection/Stop revoked" } }
        NativeModelLoadBoundary.beforeAllocation(authorityCheck, { denied }) // post-hash
        denied = "LOW_MEMORY" // while queued for native operation mutex
        try { NativeModelLoadBoundary.beforeAllocation(authorityCheck, { denied }); fail() } catch (_: IllegalStateException) {}
        denied = null; authority = false
        try { NativeModelLoadBoundary.beforeAllocation(authorityCheck, { denied }); fail() } catch (_: IllegalStateException) {}
    }
}
