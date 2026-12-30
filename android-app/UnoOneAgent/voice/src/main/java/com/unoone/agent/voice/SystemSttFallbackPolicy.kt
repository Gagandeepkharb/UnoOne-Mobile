package com.unoone.agent.voice

import android.content.Context
import androidx.core.content.edit

/**
 * 2026-11-15 owner cure: "the Listen tab says Listening and when I talk NOTHING happens".
 * Root cause, witnessed on the device: this phone has NO offline Sherpa ASR model (the
 * speech leaves are empty stubs) and `allowSystemSttFallback` was false everywhere with no
 * Settings surface — so every tap to Listen captured the intent, then refused with an error
 * the ViewModel only logged. Owner law: every command must work by voice too.
 *
 * This policy defaults the emergency on-device system recognizer ON (persisted
 * "voice_fallback/system_stt"). The recognizer is AndroidSttEngine — API 31+
 * `createOnDeviceSpeechRecognizer` + `EXTRA_PREFER_OFFLINE=true`: no cloud recognizer is
 * ever created, so the "no cloud fallback" promise stays intact. The engage is ANNOUNCED —
 * the first spoken cue says the phone's built-in recognition is in use because the fully
 * offline model is not installed yet, so the user is never silently moved off the
 * offline-first lane. Installing the Sherpa ASR model restores the fully offline path
 * automatically (the fallback engages only when the offline engine is absent).
 */
object SystemSttFallbackPolicy {
    private const val PREFS = "voice_fallback"
    private const val KEY = "system_stt"

    /** Emergency recognizer runs only when the offline engine is missing and this is on. */
    fun enabled(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, true)
    }.getOrDefault(true)

    fun setEnabled(context: Context, value: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY, value) }
        }
    }

    /** Honest, spoken once per listen, exactly when the system recognizer takes over. */
    const val NOTICE =
        "Fully offline voice model is not installed on this phone, so your phone's built-in on-device recognition is listening. Say one command."
}
