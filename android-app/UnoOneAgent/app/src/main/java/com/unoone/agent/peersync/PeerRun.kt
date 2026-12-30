package com.unoone.agent.peersync

import com.unoone.agent.personal.PersonalLedger

/** Positions, including withheld markers. Neither cursor measures task count. */
internal data class PeerCounts(val total: Long, val acknowledged: Long, val received: Int) {
    init { require(acknowledged in 0..total && received in 0..2048) }
    val pending get() = total - acknowledged

    companion object {
        fun read(state: PeerState, ledger: PersonalLedger): PeerCounts {
            val total = if (state.peer?.choice == IdentityChoice.UNIFY_ARCHIVE) {
                // Before adoption even the initial v1 mutation is archive-only.
                ledger.shared?.operations?.get(ledger.replica_id).orEmpty().size
            } else ledger.mutations.size
            return PeerCounts(total.toLong(), state.sent_ack, state.received.size)
        }
    }
}

internal const val PAGE_LIMIT = 4
internal class PeerRun(private val initial: PeerCounts, private val limit: Int) {
    init { require(limit in 1..PAGE_LIMIT) }
    private var current = initial
    private var pages = 0
    var reason = "Transfer interrupted."
        private set
    val summary get() = "Completed exchanges: $pages. Newly acknowledged local positions: ${current.acknowledged - initial.acknowledged}. Newly saved incoming positions: ${current.received - initial.received}."

    // Only called after both encrypted writes succeeded. A short page can be byte-limited.
    fun recorded(next: PeerCounts, emptyAtCursor: Boolean): Boolean {
        check(pages < limit && next.acknowledged >= current.acknowledged && next.received >= current.received)
        val progressed = next.acknowledged > current.acknowledged || next.received > current.received
        current = next
        pages++
        reason = when {
            next.pending == 0L && emptyAtCursor -> "No local positions pending. Power returned an empty page at the requested cursor."
            !progressed -> "Neither cursor advanced. Check both devices before trying again."
            pages == limit -> "Page limit reached. More changes may remain."
            else -> return true
        }
        return false
    }
}

internal data class PeerTicket(val generation: Long, val epoch: Long) {
    fun valid(generationNow: Long, epochNow: Long, unlocked: Boolean, offline: Boolean) =
        generation == generationNow && epoch == epochNow && unlocked && !offline
}
