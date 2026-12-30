package com.unoone.agent.ui.viewmodel

import com.unoone.agent.autostart.AutoStartPolicy
import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import androidx.core.content.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.unoone.agent.UnoOneApplication
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.util.Logger
import com.unoone.agent.modelmanager.ModelManager
import com.unoone.agent.safety.SecurityLevel
import com.unoone.agent.voice.VoiceLanguage
import com.unoone.agent.voice.VoiceService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsViewModel(context: Context) : ViewModel() {

    private val modelManager = ModelManager(context)
    private val appContext = context.applicationContext

    // 5D: Dark mode state persisted in SharedPreferences
    private val prefs = context.getSharedPreferences("unoone_settings", Context.MODE_PRIVATE)
    private val runtimeController = appContext as? UnoOneApplication
    private val fallbackAgentEnabled = MutableStateFlow(AgentRuntimeGate.isEnabled())
    val isAgentEnabled: StateFlow<Boolean> =
        runtimeController?.isAgentEnabled ?: fallbackAgentEnabled.asStateFlow()

    private val _modelStatuses = MutableStateFlow<List<ModelManager.ModelStatus>>(emptyList())
    val modelStatuses: StateFlow<List<ModelManager.ModelStatus>> = _modelStatuses.asStateFlow()

    private val _storageUsageMb = MutableStateFlow(0L)
    val storageUsageMb: StateFlow<Long> = _storageUsageMb.asStateFlow()

    private val _darkMode = MutableStateFlow(prefs.getBoolean("dark_mode", false))
    val darkMode: StateFlow<Boolean> = _darkMode.asStateFlow()

    // Offline voice language, persisted in the same unoone_settings store. Default English.
    private val _voiceLanguage = MutableStateFlow(VoiceLanguage.normalize(prefs.getString(VoiceLanguage.PREF_KEY, VoiceLanguage.DEFAULT)))
    val voiceLanguage: StateFlow<String> = _voiceLanguage.asStateFlow()
    private val voiceLanguagePreferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { preferences, key ->
            if (key == VoiceLanguage.PREF_KEY) {
                _voiceLanguage.value = VoiceLanguage.normalize(
                    preferences.getString(VoiceLanguage.PREF_KEY, VoiceLanguage.DEFAULT)
                )
            }
        }

    // User-selectable agent security posture (Settings → Security Level). Default STANDARD so the
    // app never silently weakens safety. The orchestrator re-reads this per tool call, so a change
    // here takes effect on the next command without a restart.
    private val _securityLevel = MutableStateFlow(SecurityLevel.current(context))
    val securityLevel: StateFlow<SecurityLevel> = _securityLevel.asStateFlow()

    init {
        // Voice commands and the Offline Languages screen can both change this preference outside
        // SettingsViewModel. Observing the source of truth keeps the landing-page language chip in
        // sync with the live STT/TTS engines instead of displaying the previous language.
        prefs.registerOnSharedPreferenceChangeListener(voiceLanguagePreferenceListener)
        refresh()
    }

    override fun onCleared() {
        prefs.unregisterOnSharedPreferenceChangeListener(voiceLanguagePreferenceListener)
        super.onCleared()
    }

    fun refresh() {
        viewModelScope.launch {
            _modelStatuses.value = modelManager.detectModels()
            _storageUsageMb.value = modelManager.getStorageUsageMb()
        }
    }

    fun ensureModelDirectories() {
        modelManager.ensureModelDirectories()
    }

    /** 5D: Toggle dark mode and persist in SharedPreferences */
    fun setDarkMode(enabled: Boolean) {
        _darkMode.value = enabled
        prefs.edit { putBoolean("dark_mode", enabled) }
    }

    fun disableAgent() {
        runtimeController?.disableAgent()
        fallbackAgentEnabled.value = false
    }

    fun enableAgent() {
        runtimeController?.enableAgent()
        fallbackAgentEnabled.value = true
    }

    /**
     * Set the agent security level (STANDARD / RELAXED / OFF) and persist it. The orchestrator
     * re-reads the pref on the next tool call, so the change is live without a restart.
     */
    fun setSecurityLevel(level: SecurityLevel) {
        _securityLevel.value = level
        SecurityLevel.set(appContext, level)
        Logger.i("SettingsViewModel: security level set to ${level.name}")
    }

    /**
     * Select the offline reply/TTS language. Input recognition remains bilingual; the shared
     * VoiceModule reuses its existing STT engine and replaces TTS only.
     */
    private val _autoStartEnabled = MutableStateFlow(prefs.getBoolean(AutoStartPolicy.PREF_KEY, false))
    val autoStartEnabled: StateFlow<Boolean> = _autoStartEnabled.asStateFlow()

    fun setAutoStart(enabled: Boolean) {
        _autoStartEnabled.value = enabled
        prefs.edit { putBoolean(AutoStartPolicy.PREF_KEY, enabled) }
    }

    private val _voiceLanguageError = MutableStateFlow<String?>(null)
    val voiceLanguageError: StateFlow<String?> = _voiceLanguageError.asStateFlow()

    fun setVoiceLanguage(code: String) {
        val normalized = VoiceLanguage.normalize(code)
        val shared = (appContext as? com.unoone.agent.UnoOneApplication)?.sharedVoiceModule
        if (shared == null) { _voiceLanguageError.value = "Voice runtime unavailable"; return }
        viewModelScope.launch {
            try {
                val (stt, tts) = shared.reinitForLanguage("", normalized)
                _voiceLanguageError.value = if (stt is com.unoone.agent.core.model.Result.Success &&
                    tts is com.unoone.agent.core.model.Result.Success) null
                    else (tts as? com.unoone.agent.core.model.Result.Error)?.message
                        ?: "Offline language change failed; install/activate the pack in Offline Languages."
            } finally {
                // Even cancellation on the post-commit dispatcher hop reflects committed truth.
                _voiceLanguage.value = shared.currentLanguage()
            }
        }
    }

    /** 5E: Clear logs via the action log DAO */
    fun clearLogs() {
        viewModelScope.launch {
            try {
                val db = com.unoone.agent.di.DatabaseProvider.getDatabase(appContext)
                db.actionLogDao().clearAll()
                Logger.i("SettingsViewModel: Logs cleared")
            } catch (e: Exception) {
                Logger.e("SettingsViewModel: Failed to clear logs", e)
            }
        }
    }

    /** 5E: Export logs to Downloads directory */
    fun exportLogs(context: Context): String {
        return try {
            val db = com.unoone.agent.di.DatabaseProvider.getDatabase(context)
            val logs = db.actionLogDao().getRecentSync(1000)
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val sb = StringBuilder()
            sb.appendLine("UnoOne Action Log Export")
            sb.appendLine("Exported: ${sdf.format(Date())}")
            sb.appendLine("===\n")
            for (log in logs) {
                sb.appendLine("[${sdf.format(Date(log.createdAt))}] ${log.status.uppercase()} - ${log.selectedTool}")
                sb.appendLine("  Input: ${log.inputText}")
                if (log.errorMessage != null) sb.appendLine("  Error: ${log.errorMessage}")
                sb.appendLine()
            }
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val file = File(downloadsDir, "unoone_logs_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())}.txt")
            file.writeText(sb.toString())
            "Exported ${logs.size} logs to ${file.absolutePath}"
        } catch (e: Exception) {
            Logger.e("SettingsViewModel: Failed to export logs", e)
            "Export failed: ${e.message}"
        }
    }
}
