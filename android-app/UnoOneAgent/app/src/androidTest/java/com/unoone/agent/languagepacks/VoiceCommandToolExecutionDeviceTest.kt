package com.unoone.agent.languagepacks

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.unoone.agent.MainActivity
import com.unoone.agent.UnoOneApplication
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.safety.SecurityLevel
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Physical regression for the application-owned route used by VoiceService after offline STT.
 * It deliberately uses the common "crope" transcript and resolves the real strong confirmation
 * while the first command is still waiting, guarding against serial-flow deadlocks.
 */
@RunWith(AndroidJUnit4::class)
class VoiceCommandToolExecutionDeviceTest {
    private lateinit var app: UnoOneApplication
    private lateinit var context: Context
    private lateinit var originalSecurityLevel: SecurityLevel

    @Before
    fun prepare() {
        context = ApplicationProvider.getApplicationContext()
        app = context as UnoOneApplication
        if (!AgentRuntimeGate.isEnabled()) app.enableAgent()
        originalSecurityLevel = SecurityLevel.current(context)
        SecurityLevel.set(context, SecurityLevel.STANDARD)
        context.startActivity(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    @After
    fun cleanUp() {
        app.orchestrator.onConfirmationRequired = null
        SecurityLevel.set(context, originalSecurityLevel)
    }

    @Test
    fun voiceSttChromeAliasLaunchesChrome() {
        app.postVoiceCommand("open google crope")

        assertTrue("Chrome was not brought to the foreground", await(12_000) {
            InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
                ?.packageName == "com.android.chrome"
        })
    }

    @Test
    fun voiceStrongConfirmedToolCanBeConfirmedWithoutQueueDeadlock() {
        // Keep the command pending for the actual spoken confirmation instead of a UI tap.
        app.orchestrator.onConfirmationRequired = { _, _ -> }
        app.postVoiceCommand("delete all notes")

        assertTrue("The strong-confirm tool did not reach its confirmation state", await(30_000) {
            app.orchestrator.timelineSteps.value.any { it.label == "Confirmation Required" }
        })
        // Confirmations resolve through capture-owned ingress only: the synthesized ingress
        // carries the LIVE pending review id and the current cancellation generation, exactly
        // as a real spoken capture would reach resolvePendingVoiceConfirmation(VoiceIngress).
        val reviewId = app.orchestrator.pendingVoiceReviewId()
        assertTrue("No pending voice confirmation was registered", reviewId != null)
        val ingress = com.unoone.agent.core.voice.VoiceIngress(
            requestId = java.util.UUID.randomUUID().toString(),
            transcript = "confirm",
            captureGlobalGeneration = com.unoone.agent.core.runtime.GlobalTaskCancellation.generation,
            captureStartMono = android.os.SystemClock.elapsedRealtime(),
            underlyingAppEvidence = null,
            liveReviewId = reviewId,
        )
        assertTrue("Spoken confirm did not resolve the pending action",
            app.orchestrator.resolvePendingVoiceConfirmation(ingress))
        assertTrue("The strong-confirm action did not complete after spoken confirmation", await(15_000) {
            app.orchestrator.timelineSteps.value.any { it.label == "Done" || it.label == "Not done" }
        })
    }

    private fun await(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(200)
        }
        return condition()
    }
}
