package com.unoone.agent.assistant

/**
 * The digest/alert policy — pure, JVM-tested, portable from the desktop assistant lane
 * (fresh_wa_digest math + quiet hours + hourly cap). No Android type appears here, so the
 * sweep engine's decisions are provable without a device. A "digest" is the assistant's
 * heads-up batch: WhatsApp arrivals + reminders; its alert discipline (≤3 lines, quiet
 * hours, hourly cap, bookkeeping committed ONLY at the same place the cursors commit)
 * mirrors the desktop sweep's at-least-once contract.
 */
object DigestPolicy {
    // Round 1 (2026-11-16): 3 → 5 so the per-channel reservation below has room without
    // dropping WhatsApp's head priority.
    const val MAX_LINES = 5
    const val MAX_SNIPPET = 240

    data class DigestLine(val heading: String, val snippet: String)

    /** Compose the lines shown to the user; empty input → empty output (no invention). */
    fun waDigest(messages: List<Pair<String, String>>): List<DigestLine> =
        messages.take(MAX_LINES).map { (sender, text) ->
            DigestLine(heading = sender.take(MAX_SENDER), snippet = text.take(MAX_SNIPPET))
        }

    /**
     * 2026-11-15 owner cure: popups were WhatsApp-only. One bounded composition across
     * WhatsApp, Gmail and Calendar arrivals (WhatsApp keeps head priority), same clips
     * and empty-input honesty as waDigest.
     */
    fun unifiedDigest(
        whatsapp: List<Pair<String, String>>,
        gmail: List<Pair<String, String>>,
        calendar: List<Pair<String, String>>,
    ): List<DigestLine> {
        // Round 1 (2026-11-16) per-channel reservation: WhatsApp keeps head priority, but
        // whenever Gmail or Calendar has an arrival it is guaranteed at least one line — a
        // WhatsApp flood can no longer crowd Google lines out entirely (the unit-proven
        // owner symptom "only WhatsApp popups"). Unused reserved room flows back in order.
        val reserved = (if (gmail.isNotEmpty()) 1 else 0) + (if (calendar.isNotEmpty()) 1 else 0)
        val waCount = minOf(whatsapp.size, MAX_LINES - reserved)
        val afterWa = MAX_LINES - waCount
        val gmailCount = minOf(gmail.size, afterWa - (if (calendar.isNotEmpty()) 1 else 0))
        val calendarCount = minOf(calendar.size, afterWa - gmailCount)
        return (whatsapp.take(waCount) + gmail.take(gmailCount) + calendar.take(calendarCount))
            .map { (sender, text) ->
                DigestLine(heading = sender.take(MAX_SENDER), snippet = text.take(MAX_SNIPPET))
            }
    }

    /** Honest overflow line: arrivals that exist but did not fit; empty when none. */
    fun overflowLine(notShown: Int): String =
        if (notShown > 0) "+$notShown more in Notification intake" else ""

    // ---------------------------------------------------------------------------
    // D2/D3 (2026-11-15 owner digest round): "What matters today" + unconfirmed
    // commitments. Both are pure section builders over already-scored/detected rows —
    // no invention: when the scorer has nothing, the section says so honestly; when
    // nothing was even in scope to score, the section is simply absent (silence is
    // honest, padding is not).
    // ---------------------------------------------------------------------------

    /** The honest nothing line shown ONLY when the lane actually inspected local data. */
    const val NOTHING_IMPORTANT = "Nothing needs attention today (this phone)"

    /**
     * "What matters today" section lines. Scored items come from [MailImportanceScorer];
     * [hadCandidates] records that gmail/calendar/reminder data was actually in scope —
     * with candidates and no scores the owner gets the honest nothing line; with no
     * candidates at all the section says nothing (never fabricated).
     */
    fun importanceSection(
        scored: List<MailImportanceScorer.Scored>,
        hadCandidates: Boolean,
    ): List<String> = when {
        scored.isNotEmpty() ->
            listOf("What matters today:") + scored.map { "• ${it.heading}: ${it.snippet} (${it.reason})" }
        hadCandidates -> listOf("What matters today: $NOTHING_IMPORTANT")
        else -> emptyList()
    }

    /**
     * Round 1 (2026-11-16): the honest nothing-line is an IN-APP status, never a
     * notification — an assistant that interrupts to say nothing needs attention teaches
     * the owner to mute it. True only for the "data in scope, nothing scored" case.
     */
    fun isNothingOnly(scored: List<MailImportanceScorer.Scored>, hadCandidates: Boolean): Boolean =
        scored.isEmpty() && hadCandidates

    /**
     * D3 "you wrote" section: unconfirmed commitments from the owner's own notes/memories.
     * Nothing is ever created automatically — the line carries a copy-ready prefilled
     * command whose ONLY path is the existing review dialog, and the header says so.
     */
    fun commitmentsSection(commitments: List<CommitmentDetector.Commitment>): List<String> {
        if (commitments.isEmpty()) return emptyList()
        return listOf("You wrote (nothing is set automatically):") + commitments.map { c ->
            "• From ${c.source}: \"${c.text}\" — say or type \"Remind me to ${c.prefillTitle}\" to review a reminder"
        }
    }

    const val MAX_SENDER = 60

    /**
     * Alert bookkeeping persisted in the runtime digest state.
     *
     * Round 1 (2026-11-16) truthfulness fields — all live inside the existing
     * `digestStateJson` column, so there is NO Room schema change:
     *  - [marks]: per-channel last-alerted notification id. A digest only carries arrivals
     *    past the marker, and the marker advances ONLY when a digest is actually posted.
     *  - [shown]: item key → local day stamp it was last surfaced. "What matters",
     *    upcoming reminders and commitments surface at most once per local day.
     *  - [dismissed]: commitment keys the owner dismissed; never resurfaced.
     */
    data class AlertState(
        val alertsThisHour: Int = 0,
        val hourWindowStart: Long = 0,
        val lastAlertAt: Long = 0,
        val marks: Map<String, Long> = emptyMap(),
        val shown: Map<String, Int> = emptyMap(),
        val dismissed: Set<String> = emptySet(),
    ) {
        fun encode(): String = buildString {
            append("{\"alertsThisHour\":").append(alertsThisHour)
            append(",\"hourWindowStart\":").append(hourWindowStart)
            append(",\"lastAlertAt\":").append(lastAlertAt)
            append(",\"v\":").append(STATE_VERSION)
            for ((channel, id) in marks.entries.sortedBy { it.key }) {
                if (SAFE_KEY.matches(channel)) append(",\"mark_").append(channel).append("\":").append(id)
            }
            append(",\"shown\":\"")
            // Insertion order is kept and the NEWEST entries win the bound, so an overflow
            // can only forget the oldest key — never the one that was just shown/dismissed
            // (a key-sorted cut re-alerted the same items every tick).
            append(shown.entries.filter { SAFE_KEY.matches(it.key) }
                .takeLast(MAX_TRACKED).joinToString(";") { "${it.key}:${it.value}" })
            append("\",\"dismissed\":\"")
            append(dismissed.filter { SAFE_KEY.matches(it) }.takeLast(MAX_TRACKED).joinToString(";"))
            append("\"}")
        }

        fun mark(channel: String): Long = marks[channel] ?: 0L
        fun shownOn(key: String, day: Int): Boolean = shown[key] == day
    }

    /** Bound on tracked shown/dismissed keys so the state row can never grow without limit. */
    const val MAX_TRACKED = 160
    const val STATE_VERSION = 2
    private val SAFE_KEY = Regex("[a-z0-9_]{1,40}")
    /** Built from the intake constants so a renamed channel can never silently lose its marker. */
    val MARK_CHANNELS: List<String> = listOf(WhatsAppIntake.CHANNEL, GoogleIntake.GMAIL, GoogleIntake.CALENDAR)

    /**
     * True for the pre-Round-1 state (three fields, no markers) or no state at all. The
     * engine uses this once, on the first sweep after an upgrade, to seed the markers at
     * the already-stored rows so old history is not re-announced as new arrivals.
     */
    fun isLegacyState(raw: String?): Boolean =
        raw.isNullOrBlank() || !Regex("\"v\":$STATE_VERSION[,}]").containsMatchIn(raw)

    /** Stable, storage-safe key for one surfaced item (FNV-1a over normalized text). */
    fun itemKey(kind: String, text: String): String {
        var hash = -0x340d631b7bdddcdbL
        for (c in text.trim().lowercase(java.util.Locale.ROOT)) {
            hash = (hash xor c.code.toLong()) * 0x100000001b3L
        }
        return kind + "_" + java.lang.Long.toHexString(hash)
    }

    /** Local calendar day stamp (yyyyDDD) — "once per day" follows the owner's wall clock. */
    fun localDay(now: Long): Int {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = now
        return cal.get(java.util.Calendar.YEAR) * 1000 + cal.get(java.util.Calendar.DAY_OF_YEAR)
    }

    /**
     * Decision for "may the sweep post one alert right now?" — quiet hours fully suppress,
     * and the hourly cap counts ONE alert per slot regardless of how many items arrived
     * (a digest is one alert, mirroring the desktop rule). The returned state is what the
     * caller MUST commit at the same place it commits its cursors.
     */
    data class AlertDecision(val mayAlert: Boolean, val reason: String, val newState: AlertState)

    fun evaluate(state: AlertState, prefs: AssistantPrefs, now: Long, quiet: Boolean): AlertDecision {
        if (quiet) return AlertDecision(false, "quiet hours", state)
        val window = 60L * 60_000
        val start = if (now - state.hourWindowStart >= window) now else state.hourWindowStart
        val count = if (now - state.hourWindowStart >= window) 0 else state.alertsThisHour
        return if (count >= prefs.maxAlertsPerHour) {
            AlertDecision(false, "hourly cap ($count/${prefs.maxAlertsPerHour})", state.copy(hourWindowStart = start, alertsThisHour = count))
        } else {
            AlertDecision(true, "ok", state.copy(hourWindowStart = start, alertsThisHour = count + 1, lastAlertAt = now))
        }
    }

    fun decodeAlertState(raw: String?): AlertState {
        if (raw.isNullOrBlank()) return AlertState()
        fun grab(key: String): Long {
            val needle = "\"$key\":"
            val start = raw.indexOf(needle).takeIf { it >= 0 } ?: return 0
            val from = start + needle.length
            var i = from
            var seenDigit = false
            var result = 0L
            while (i < raw.length) {
                val c = raw[i]
                if (c.isDigit()) { seenDigit = true; result = result * 10 + (c - '0'); i++ } else break
            }
            return if (seenDigit) result else 0
        }
        fun grabText(key: String): String {
            val needle = "\"$key\":\""
            val start = raw.indexOf(needle).takeIf { it >= 0 } ?: return ""
            val from = start + needle.length
            val end = raw.indexOf('"', from).takeIf { it >= 0 } ?: return ""
            return raw.substring(from, end)
        }
        val marks = MARK_CHANNELS.mapNotNull { channel ->
            grab("mark_$channel").takeIf { it > 0 }?.let { channel to it }
        }.toMap()
        val shown = grabText("shown").split(';').mapNotNull { entry ->
            val key = entry.substringBefore(':', "")
            val day = entry.substringAfter(':', "").toIntOrNull()
            if (SAFE_KEY.matches(key) && day != null) key to day else null
        }.takeLast(MAX_TRACKED).toMap()
        val dismissed = grabText("dismissed").split(';').filter { SAFE_KEY.matches(it) }
            .takeLast(MAX_TRACKED).toSet()
        return AlertState(grab("alertsThisHour").toInt(), grab("hourWindowStart"), grab("lastAlertAt"),
            marks, shown, dismissed)
    }
}