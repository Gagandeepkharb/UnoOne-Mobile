package com.unoone.agent.core.voice

/**
 * 2026-12-22 owner liveness cure ("has to load the AI model every time"): the sticky
 * [com.unoone.agent.voice.VoiceService] restart recreates the process with NO brain, and only a
 * visible Activity resume used to restore it. The voice module cannot depend on the app layer
 * (app depends on voice), so the app registers a warm-restore lambda here at process start and
 * the voice service invokes it on every sticky restart — the brain re-loads from the remembered
 * selection without the owner ever reopening the app. The hook is deliberately a single optional
 * lambda: no load authority, no lane bypass, and the caller's own admission/consent gates still
 * apply inside the registered lambda.
 */
object BrainWarmHook {
    @Volatile
    var requestWarmLoad: (() -> Unit)? = null
}
