package com.unoone.agent.storage.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.unoone.agent.storage.entity.AssistantRuntimeEntity

/** Single-row runtime state for the assistant sweep (cursors, prefs, alert bookkeeping). */
@Dao
interface AssistantRuntimeDao {
    @Query("SELECT * FROM assistant_runtime WHERE id = 'runtime' LIMIT 1")
    suspend fun get(): AssistantRuntimeEntity?

    /** REPLACE: the sweep's committed state always wins — crash-mid-sweep re-derives. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AssistantRuntimeEntity)

    @Query("DELETE FROM assistant_runtime")
    suspend fun deleteAll(): Int
}