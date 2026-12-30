package com.unoone.agent.core.model

import org.junit.Assert.*
import org.junit.Test
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.Executors

/** Tiny fixtures only. Native ACK is simulated here; these are not device/JNI proofs. */
class ModelArtifactLeasesTest {
    private fun denied(block: () -> Unit) { try { block(); fail("writer entered retained bytes") } catch (_: IllegalStateException) {} }
    @Test fun verificationResidentAndRollbackPinsExcludeEveryWriterAcrossThreads() {
        val id = "lease-${UUID.randomUUID()}"
        val original = ModelArtifactLeases.read(id)
        val rollback = ModelArtifactLeases.read(id)
        val executor = Executors.newSingleThreadExecutor()
        try {
            executor.submit { denied { ModelArtifactLeases.write(id).close() } }.get()
            // Native close ACK releases residency, but snapshot remains pinned across candidate work.
            executor.submit { original.close() }.get()
            denied { ModelArtifactLeases.write(id).close() }
            rollback.close()
            executor.submit { ModelArtifactLeases.write(id).use { it.checkFor(id) } }.get()
        } finally { original.close(); rollback.close(); executor.shutdownNow() }
    }
    @Test fun failedCloseQuarantineRetainsReadAfterCallerReferenceCloses() {
        val spec = BrainModelRegistry.defaultProfile
        val lease = ModelArtifactLeases.read(spec.manifestId)
        var resourceCloses = 0
        val asset = VerifiedModelAsset("/fixture/model.gguf", spec, 42, Closeable { resourceCloses++; lease.close() })
        val native = asset.retain()
        asset.close() // cancelled caller drops only its own reference
        assertEquals(0, resourceCloses)
        denied { ModelArtifactLeases.write(spec.manifestId).close() }
        // Quarantined owner MUST NOT call close without ACK; this line represents eventual ACK.
        native.close()
        assertEquals(1, resourceCloses)
        ModelArtifactLeases.write(spec.manifestId).close()
    }
    @Test fun writerTokenIsExplicitAndCannotBeReusedAfterRelease() {
        val id = "writer-${UUID.randomUUID()}"
        val writer = ModelArtifactLeases.write(id)
        denied { ModelArtifactLeases.read(id).close() }
        ModelArtifactLeases.writing(id, writer) { it.checkFor(id) }
        denied { ModelArtifactLeases.writing("another-id", writer) {} }
        writer.close()
        denied { ModelArtifactLeases.writing(id, writer) {} }
        ModelArtifactLeases.read(id).close()
    }
}
