package com.unoone.agent.task

import com.unoone.agent.core.task.*
import com.unoone.agent.core.device.DeviceOutcomeStatus
import com.unoone.agent.NativeDeviceGoal
import com.unoone.agent.core.model.ToolCall
import com.unoone.agent.distribution.DistributionBuild
import com.unoone.agent.phonecontrol.ChromeLookup
import kotlinx.serialization.json.JsonPrimitive

/** Shared classification; accounting happens at the actual ActionExecutor boundary. */
internal object NativeToolEffects {
    /**
     * A restricted host can open an exact draft for the user, but cannot operate
     * the target app. None of these tools is a read-class grant. Admission,
     * permission checks and dispatch must use the same argument-bound call.
     * Keep the stronger write capability on hosts that can press Send.
     */
    fun capability(call: ToolCall): TaskCapability {
        if (!DistributionBuild.DEVELOPMENT) {
            when (call.tool) {
                "open_calendar_insert", "create_calendar_event", "send_whatsapp",
                "draft_whatsapp_message", "send_prepared_whatsapp" -> return TaskCapability.UI_OPEN
                "open_url" -> {
                    val url = (call.args["url"] as? JsonPrimitive)?.content
                    // Only the canonical Chrome search handoff can take this path.
                    if (url != null && ChromeLookup.fromSearchLink(url) == url) return TaskCapability.UI_OPEN
                }
            }
        }
        return capability(call.tool)
    }

    fun capability(tool: String): TaskCapability = when (tool) {
        "search_notes", "list_notes", "read_note", "summarize_text", "check_calendar",
        "check_calendar_conflict", "resolve_contact" -> TaskCapability.LOCAL_READ
        "save_note", "create_note", "delete_notes", "delete_all_notes" -> TaskCapability.LOCAL_WRITE
        "read_screen", "ocr_screen", "describe_scene" -> TaskCapability.UI_READ
        // 2026-11-15: both web-read lanes are pure network reads — honest BROWSER class, not UI_WRITE.
        "web_search", "web_research" -> TaskCapability.BROWSER
        "record_voice_note", "speak", "speak_response" -> TaskCapability.AUDIO
        // 2026-12-22 capability-cure (harness audit B1): a read-class app open is a launcher
        // startActivity — a visible foreground change, NOT device automation. A dedicated class
        // keeps DistributionPolicy's UI_WRITE admission guard meaningful: scopes no longer carry
        // UI_WRITE wholesale, so restricted builds still admit command lanes and never confuse a
        // launch with automation.
        "open_app", "open_chrome", "open_calendar" -> TaskCapability.UI_OPEN
        else -> TaskCapability.UI_WRITE
    }
}

/** A bounded native postcondition is evidence for its step, not necessarily the user's wider task. */
internal fun deviceTaskResult(status: DeviceOutcomeStatus, goal: NativeDeviceGoal): TaskResult = when (status) {
    DeviceOutcomeStatus.VERIFIED -> TaskResult(if (goal.isActionOnly()) TaskOutcome.ACTION_VERIFIED else TaskOutcome.VERIFIED)
    DeviceOutcomeStatus.NEEDS_USER -> TaskResult(TaskOutcome.NEEDS_USER)
    DeviceOutcomeStatus.FAILED -> TaskResult(TaskOutcome.FAILED, TaskReason.WORKER_FAILED)
    DeviceOutcomeStatus.LIMIT_REACHED -> TaskResult(TaskOutcome.FAILED, TaskReason.BUDGET_EXHAUSTED)
}

private fun NativeDeviceGoal.isActionOnly(): Boolean = when (this) {
    is NativeDeviceGoal.OpenApp, is NativeDeviceGoal.ReadScreen -> false
    is NativeDeviceGoal.Current -> command != "read"
    is NativeDeviceGoal.Sequence -> goals.any { it.isActionOnly() }
    // Find establishes visible text, not the identity or completion of the referenced chat/task.
    is NativeDeviceGoal.Find, is NativeDeviceGoal.Click, is NativeDeviceGoal.SetField,
    is NativeDeviceGoal.Interact, is NativeDeviceGoal.Back, is NativeDeviceGoal.Scroll,
    is NativeDeviceGoal.NeedsUser -> true
}

internal fun deviceTaskReport(result: TaskResult, reason: String): String =
    if (result.outcome == TaskOutcome.ACTION_VERIFIED)
        "Action verified. The wider task was not established as complete. $reason"
    else reason
