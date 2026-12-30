package com.unoone.agent.modelmanager

/** Shared streaming extraction seam. No bytes above the reviewed cap may reach output. */
internal class ArchiveExpansionBudget(private val maximum: Long) {
    private var written = 0L
    init { require(maximum > 0) }
    fun consume(bytes: Long) {
        require(bytes >= 0)
        val next = Math.addExact(written, bytes)
        require(next <= maximum) { "Reviewed archive expansion cap exceeded" }
        written = next
    }
}
