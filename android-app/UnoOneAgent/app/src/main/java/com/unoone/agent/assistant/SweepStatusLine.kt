package com.unoone.agent.assistant

/**
 * Round 1 (2026-11-16): the in-app home of the sweep's honest status. The nothing-line
 * ("Nothing needs attention today (this phone)") is no longer pushed as a notification;
 * it is shown here, on the Notification intake screen, with the time of the check that
 * produced it. Pure and JVM-tested. No row / never swept → empty (no claim is made).
 */
object SweepStatusLine {
    fun render(lastSweep: Pair<Long, String>?, format: (Long) -> String = ::clock): String {
        val (at, note) = lastSweep ?: return ""
        if (at <= 0L || note.isBlank()) return ""
        return "Assistant last checked at ${format(at)}: ${note.take(200)}"
    }

    private fun clock(at: Long): String =
        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at))
}
