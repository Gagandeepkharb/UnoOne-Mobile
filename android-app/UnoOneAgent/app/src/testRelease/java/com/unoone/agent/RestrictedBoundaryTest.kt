package com.unoone.agent

import com.unoone.agent.core.device.DeviceOutcomeStatus
import com.unoone.agent.core.task.TaskCapability
import com.unoone.agent.core.task.TaskScope
import com.unoone.agent.distribution.DistributionPolicy
import com.unoone.agent.task.admittedDeviceTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** These invariants apply specifically to the restricted, non-automation artifact. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestrictedBoundaryTest {
    @Test fun screenWorkIsRejectedBeforeAnyObservationOrPlanning() = admittedDeviceTest {
        val pkg = "com.google.android.gm"
        val session = DeviceAgentSession(
            brainProvider = { error("Restricted session touched the planner") },
            adapterProvider = { error("Restricted session touched the screen") },
            enabled = { true },
            foregroundPackage = { error("Restricted session looked up the foreground") })
        for (goal in listOf(NativeDeviceGoal.OpenApp(pkg), NativeDeviceGoal.ReadScreen(pkg),
                NativeDeviceGoal.Click(pkg, "Search"), NativeDeviceGoal.Back(pkg))) {
            val outcome = session.run(goal)
            assertEquals(DeviceOutcomeStatus.NEEDS_USER, outcome.status)
            assertEquals(DistributionPolicy.RESTRICTED_REASON, outcome.reason)
            assertEquals(0, outcome.steps)
        }
    }

    @Test fun aDraftGrantCannotCarryScreenAccess() {
        assertFalse(DistributionPolicy.allowsDeviceAutomation())
        assertTrue(DistributionPolicy.admits(TaskScope(setOf(TaskCapability.UI_OPEN))))
        for (cap in listOf(TaskCapability.UI_READ, TaskCapability.UI_WRITE))
            assertFalse(DistributionPolicy.admits(TaskScope(setOf(TaskCapability.UI_OPEN, cap))))
    }
}
