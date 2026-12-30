package com.unoone.agent.storage

import android.content.Context
import com.unoone.agent.core.task.ModelSelectionPersistence

/** Persisted user model choice. Absence means the one-time legacy selection migration is pending. */
class PreferencesManager(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("unoone_settings", Context.MODE_PRIVATE)

    // All instances (including self-heal/Owl readers) share the process fail-closed latch.
    private val selection = synchronized(selectionLock) {
        selectionPersistence ?: ModelSelectionPersistence(
            read = { preferences.getString(KEY_SELECTED_BRAIN, null) },
            commit = { value ->
                val edit = preferences.edit()
                if (value == null) edit.remove(KEY_SELECTED_BRAIN) else edit.putString(KEY_SELECTED_BRAIN, value)
                edit.commit()
            }
        ).also { selectionPersistence = it }
    }

    val selectedBrainManifestId: String?
        get() = selection.current()

    /** Call off the main thread; commit before exposing the new runtime selection. */
    fun setSelectedBrainManifestId(manifestId: String) {
        selection.set(manifestId)
    }

    companion object {
        private val selectionLock = Any()
        private var selectionPersistence: ModelSelectionPersistence? = null
        private const val KEY_SELECTED_BRAIN = "selected_brain_manifest_id"
    }
}
