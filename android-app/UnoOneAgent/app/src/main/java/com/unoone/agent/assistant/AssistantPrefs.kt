package com.unoone.agent.assistant

/**
 * Assistant sweep preferences — the mobile counterpart of the desktop AssistantRuntime
 * AlertPrefs (quiet hours + alert rate policy). Encoded as a tiny hand-rolled JSON so this
 * file stays dependency-free and JVM-test-pure (no Android or kotlinx dependency in the
 * storage roundtrip). Unknown fields in stored JSON are ignored; decode never throws —
 * corrupt state honestly resets to defaults rather than breaking the sweep.
 */
data class AssistantPrefs(
    val enabled: Boolean = true,
    /** Quiet hours as minutes-of-day; -1/-1 = disabled. A window may wrap midnight. */
    val quietStartMinute: Int = -1,
    val quietEndMinute: Int = -1,
    val maxAlertsPerHour: Int = DEFAULT_MAX_ALERTS_PER_HOUR,
    val alertLeadMinutes: Int = DEFAULT_ALERT_LEAD_MINUTES,
    /** The push morning-brief window as local hours. Defaults match life/MorningBrief. */
    val briefFromHour: Int = DEFAULT_BRIEF_FROM_HOUR,
    val briefUntilHour: Int = DEFAULT_BRIEF_UNTIL_HOUR,
) {
    /** True when [minuteOfDay] falls inside the configured quiet window. */
    fun isQuietHour(minuteOfDay: Int): Boolean {
        if (quietStartMinute < 0 || quietEndMinute < 0 || quietStartMinute == quietEndMinute) return false
        return if (quietStartMinute < quietEndMinute) {
            minuteOfDay in quietStartMinute until quietEndMinute
        } else {
            minuteOfDay >= quietStartMinute || minuteOfDay < quietEndMinute
        }
    }

    fun encode(): String {
        val sb = StringBuilder(96)
        sb.append("{\"enabled\":").append(enabled)
        sb.append(",\"quietStartMinute\":").append(quietStartMinute)
        sb.append(",\"quietEndMinute\":").append(quietEndMinute)
        sb.append(",\"maxAlertsPerHour\":").append(maxAlertsPerHour)
        sb.append(",\"alertLeadMinutes\":").append(alertLeadMinutes)
        sb.append(",\"briefFromHour\":").append(briefFromHour)
        sb.append(",\"briefUntilHour\":").append(briefUntilHour).append('}')
        return sb.toString()
    }

    companion object {
        /** Mirrors the desktop assistant defaults. */
        const val DEFAULT_MAX_ALERTS_PER_HOUR = 3
        const val DEFAULT_ALERT_LEAD_MINUTES = 60
        /** Morning-brief window defaults (kept in sync with life/MorningBrief). */
        const val DEFAULT_BRIEF_FROM_HOUR = 7
        const val DEFAULT_BRIEF_UNTIL_HOUR = 12

        private fun grab(src: String, key: String): Int? {
            val needle = "\"$key\":"
            val start = src.indexOf(needle).takeIf { it >= 0 } ?: return null
            val from = start + needle.length
            var i = from
            var seenDigit = false
            var negative = false
            var result = 0L
            while (i < src.length) {
                val c = src[i]
                when {
                    c == '-' && !seenDigit -> negative = true
                    c.isDigit() -> { seenDigit = true; result = result * 10 + (c - '0') }
                    else -> break
                }
                i++
            }
            if (!seenDigit) return null
            return (if (negative) -result else result).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        }

        private fun grabBool(src: String, key: String): Boolean? {
            val needle = "\"$key\":"
            val start = src.indexOf(needle).takeIf { it >= 0 } ?: return null
            val at = start + needle.length
            // Corrupt stores (e.g. `{"enabled":` with no value) must fall back to
            // defaults, never silently read as false and disable the agent.
            return when {
                src.regionMatches(at, "true", 0, 4, ignoreCase = true) -> true
                src.regionMatches(at, "false", 0, 5, ignoreCase = true) -> false
                else -> null
            }
        }

        fun decode(raw: String?): AssistantPrefs {
            if (raw.isNullOrBlank()) return AssistantPrefs()
            val enabled = grabBool(raw, "enabled") ?: true
            // Brief window: range-checked AND inversion-checked — an inverted or
            // corrupted window honestly resets to the shipped 07:00-12:00 default.
            val from = (grab(raw, "briefFromHour") ?: DEFAULT_BRIEF_FROM_HOUR)
                .takeIf { it in 0..23 } ?: DEFAULT_BRIEF_FROM_HOUR
            val until = (grab(raw, "briefUntilHour") ?: DEFAULT_BRIEF_UNTIL_HOUR)
                .takeIf { it in 1..24 } ?: DEFAULT_BRIEF_UNTIL_HOUR
            val briefFrom: Int
            val briefUntil: Int
            if (from < until) { briefFrom = from; briefUntil = until }
            else { briefFrom = DEFAULT_BRIEF_FROM_HOUR; briefUntil = DEFAULT_BRIEF_UNTIL_HOUR }
            return AssistantPrefs(
                enabled = enabled,
                quietStartMinute = grab(raw, "quietStartMinute") ?: -1,
                quietEndMinute = grab(raw, "quietEndMinute") ?: -1,
                maxAlertsPerHour = (grab(raw, "maxAlertsPerHour") ?: DEFAULT_MAX_ALERTS_PER_HOUR).coerceIn(1, 20),
                alertLeadMinutes = (grab(raw, "alertLeadMinutes") ?: DEFAULT_ALERT_LEAD_MINUTES).coerceIn(5, 720),
                briefFromHour = briefFrom,
                briefUntilHour = briefUntil,
            )
        }
    }
}