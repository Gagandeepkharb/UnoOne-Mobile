package com.unoone.agent.storage.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "memories",
    indices = [
        Index("key", unique = true),
        Index("type")
    ]
)
data class MemoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val key: String,
    val value: String,
    val type: String = "general", // e.g. preference, correction, pattern
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    /**
     * Link to the encrypted vault mirror once this memory is written there, null while it exists
     * only locally. The encrypted Room database on the phone is authoritative: a SQLite trigger
     * queues every eligible write in the outbox table inside the same transaction, so a mirror
     * failure can never lose it. The mirror drains after each write and again when the vault opens,
     * then stamps this column. The vault is a durable mirror, not a second source of truth.
     */
    val vaultRecordId: String? = null,
    /**
     * Revision of the vault record this row last wrote. Memories UPSERT (storePreference), so a
     * value change rewrites the SAME vault record with revision+1; the outbox keeps the minted
     * record id stable across retries so an interrupted write never duplicates a record.
     */
    val vaultRevision: Int = 1
) {
    companion object {
        /** Planner outcome rows (upserted by MemoryModule.storeOutcome); ledger rows share this lane. */
        const val TYPE_OUTCOME = "outcome"
    }
}