package com.unoone.agent.ui.screens
import org.junit.Assert.*
import org.junit.Test
class CameraReadingTest {
    @Test fun privateAndBlankFramesAreNotRead() {
        assertFalse(cameraReading("OTP 348257").contains("348257"));assertTrue(cameraReading("पासवर्ड 1234").contains("withheld"))
        assertTrue(cameraReading("  ").startsWith("No clear text"))
    }
    @Test fun partialReadsAreDescribedAsEstimates() {
        val r=cameraReading("Next stop Delhi. ".repeat(45));assertTrue(r.startsWith("Snapshot, possible text"));assertTrue(r.contains("beginning"));assertTrue(r.length<450)
    }
}
