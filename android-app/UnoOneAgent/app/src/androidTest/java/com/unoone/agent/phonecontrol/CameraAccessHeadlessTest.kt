package com.unoone.agent.phonecontrol

import android.Manifest
import com.unoone.agent.core.model.CanonicalToolRegistry
import com.unoone.agent.core.safety.PermissionRequirement
import com.unoone.agent.core.safety.ToolPermissionRegistry
import com.unoone.agent.core.model.RiskLevel
import com.unoone.agent.safetyguard.SafetyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Real on-device, HEADLESS proof of the camera-access wiring (the "option to access camera" the
 * user asked for). UnoOne reaches the camera through the canonical `open_camera` tool —
 * launches the system camera (MediaStore.ACTION_IMAGE_CAPTURE), risk CONFIRM, gated on the
 * CAMERA runtime permission. The offline camera text-reader consumes the same CAMERA grant.
 *
 * This test proves the capability is REGISTERED, PERMISSION-GATED, and SAFETY-CLASSIFIED on the
 * device — the accurate, no-dummy headless proof. It does NOT capture a real photo or run live
 * object detection (those need camera hardware + a preview surface and are manual device gates in
 * DEVICE_VERIFICATION.md §7). No fake capture is performed.
 *
 * Run: am instrument -e class com.unoone.agent.phonecontrol.CameraAccessHeadlessTest \
 *   com.unoone.agent.test/androidx.test.runner.AndroidJUnitRunner
 */
class CameraAccessHeadlessTest {

    private val guard = SafetyGuard()

    @Test
    fun cameraToolsAreCanonical() {
        assertTrue("open_camera must be a canonical tool", CanonicalToolRegistry.isKnown("open_camera"))
    }

    @Test
    fun openCameraIsGatedOnCameraPermissionAndConfirmRisk() {
        assertEquals(
            "open_camera must require the CAMERA runtime permission",
            listOf(Manifest.permission.CAMERA),
            ToolPermissionRegistry.runtimePermissionsFor("open_camera")
        )
        assertEquals(
            "open_camera must be CONFIRM risk (launching the camera is user-visible)",
            RiskLevel.CONFIRM,
            guard.classify("open_camera")
        )
    }

    @Test
    fun ocrPathDoesNotRequireCamera() {
        // OCR runs on a MediaProjection screenshot, NOT the camera. Guards against accidentally
        // coupling the screen-reading path to a camera permission.
        val ocrReqs = ToolPermissionRegistry.requirementsFor("ocr_screen")
        assertTrue(
            "ocr_screen must NOT require the CAMERA permission (got: $ocrReqs)",
            ocrReqs.none { it is PermissionRequirement.RuntimePerm && it.permission == Manifest.permission.CAMERA }
        )
        assertTrue(
            "ocr_screen must require MediaProjection (got: $ocrReqs)",
            ocrReqs.any { it is PermissionRequirement.MediaProjection }
        )
    }
}