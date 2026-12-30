package com.unoone.agent.voice.tts

import com.unoone.agent.core.latency.*
import com.unoone.agent.voice.VoiceLatency
import android.content.Context
import com.unoone.agent.modelmanager.ModelType
import com.unoone.agent.voice.stt.SpeechModelIntegrity
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.util.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class SynthesizedSpeech(
    val samples: FloatArray,
    val sampleRate: Int
) {
    fun toPcm16(): ByteArray {
        val pcm = ByteArray(samples.size * 2)
        samples.forEachIndexed { index, sample ->
            val value = (sample.coerceIn(-1f, 1f) * 32767f).toInt()
            pcm[index * 2] = (value and 0xFF).toByte()
            pcm[index * 2 + 1] = ((value ushr 8) and 0xFF).toByte()
        }
        return pcm
    }
}

/**
 * Production offline TTS using Sherpa-ONNX VITS models: `model.onnx` + `tokens.txt`.
 *
 * Supports two frontend families, auto-detected from the model folder contents:
 * - **espeak frontend** (English Coqui `vits-coqui-en-ljspeech`): an `espeak-ng-data/` directory is
 *   present alongside the model → `dataDir` is set to it. This is the original shipped path.
 * - **character frontend** (Indic MMS TTS from `willwade/mms-tts-multilingual-models-onnx`): no
 *   `espeak-ng-data/` directory → `dataDir` is left empty and Sherpa auto-detects the character
 *   frontend from the model metadata. One model per language (Hindi/Bengali/Tamil/Telugu/Kannada/
 *   Malayalam), each ~114 MB.
 *
 * Real direct-API implementation (no reflection). Generates PCM via Sherpa and plays it through
 * the shared [TtsPlayer] (AudioTrack). Degrades gracefully if the native `.so` fails to load.
 */
class SherpaTtsEngine(private val context: Context, private val modelDir: String) {

    private val player = TtsPlayer(context)
    // Native generation is blocking and ignores coroutine cancellation. Serialize requests and
    // invalidate every pre-stop request so queued speech cannot play after it was meant to be
    // stopped. New speech after the stop uses the new epoch normally.
    private val synthesisMutex = Mutex()
    private val speechEpoch = AtomicLong(0L)
    @Volatile
    private var tts: OfflineTts? = null
    @Volatile
    private var initialized = false
    private var closeAttempted = false
    private val closeLatch = com.unoone.agent.voice.stt.NativeCloseLatch()

    @Synchronized
    fun initialize(): Result<Unit> {
        if (closeAttempted) return Result.Error("TTS already closed/quarantined")
        if (initialized) return Result.Success(Unit)
        return try {
            SpeechModelIntegrity.requireVerified(context, modelDir, ModelType.tts)
            Logger.i("SherpaTtsEngine: Checking model files in $modelDir")
            val model = File("$modelDir/model.onnx")
            val tokens = File("$modelDir/tokens.txt")
            if (!model.exists() || !tokens.exists()) {
                return Result.Error("Sherpa TTS model files missing. Please download models to: $modelDir")
            }

            // Auto-detect the frontend: espeak (English Coqui) when its data dir is present,
            // character (Indic MMS) otherwise. Sherpa derives the frontend from the model when
            // dataDir is empty, so the MMS path needs no phoneme table.
            val espeakData = File("$modelDir/espeak-ng-data")
            val espeakFrontend = usesEspeakFrontend(modelDir)

            val vits = OfflineTtsVitsModelConfig().apply {
                this.model = model.absolutePath
                this.tokens = tokens.absolutePath
                dataDir = if (espeakFrontend) espeakData.absolutePath else ""
            }
            val modelConfig = OfflineTtsModelConfig().apply {
                this.vits = vits
                numThreads = 2
            }
            val config = OfflineTtsConfig().apply {
                this.model = modelConfig
            }

            // Models live on external storage (absolute paths); pass a null assetManager so
            // Sherpa-ONNX uses newFromFile(). A non-null AssetManager makes Sherpa resolve the
            // absolute path through the APK assets, fail, and fatally abort the process
            // (k2-fsa/sherpa-onnx#2562). See Phase 6 device evidence.
            tts = OfflineTts(null, config)
            initialized = true
            Logger.i("SherpaTtsEngine: Offline TTS initialized (${if (espeakFrontend) "espeak" else "MMS/character"} frontend, 2 threads)")
            Result.Success(Unit)
        } catch (e: Throwable) {
            Logger.e("SherpaTtsEngine: Initialization failed: ${e::class.java.simpleName}: ${e.message}")
            releaseChecked()
            initialized = false
            Result.Error("Sherpa TTS unavailable: ${e.message}")
        }
    }

    @Synchronized
    fun speak(text: String): Result<Unit> {
        if (text.isBlank()) return Result.Success(Unit)
        val epoch = speechEpoch.get()
        return when (val generated = synthesizeInternal(text)) {
            is Result.Error -> generated
            is Result.Success -> enqueue(generated.data, epoch, null)
        }
    }

    @Synchronized
    private fun enqueue(audio: SynthesizedSpeech, epoch: Long, trace: LatencyToken?): Result<Unit> {
        if (epoch != speechEpoch.get() || !initialized) return Result.Error("Speech interrupted")
        VoiceLatency.recorder.mark(trace, LatencyStage.AUDIO_ENQUEUE)
        val playback = player.playPcm(audio.samples, audio.sampleRate)
        if (epoch != speechEpoch.get()) {
            player.stop()
            return Result.Error("Speech interrupted")
        }
        return playback
    }

    /**
     * Generates offline speech without playing it. Used by the on-device speech round-trip gate and
     * future save/share-audio features; it exercises the exact same native synthesis path as speak.
     */
    @Synchronized
    fun synthesize(text: String): Result<SynthesizedSpeech> = synthesizeInternal(text)

    private fun synthesizeInternal(text: String): Result<SynthesizedSpeech> {
        val engine = tts
        if (!initialized || engine == null) {
            return Result.Error("SherpaTtsEngine not initialized")
        }
        if (text.isBlank()) return Result.Error("Text is empty")
        return try {
            val audio = engine.generate(text, 0, 1.0f)
            if (audio.samples.isEmpty()) {
                Result.Error("TTS produced no audio")
            } else {
                Result.Success(SynthesizedSpeech(audio.samples, audio.sampleRate))
            }
        } catch (e: Throwable) {
            Logger.e("SherpaTtsEngine: Speech generation failed: ${e::class.java.simpleName}: ${e.message}")
            Result.Error("TTS synthesis failed: ${e.message}")
        }
    }

    /** Render one buffer ahead on a background thread. Only this session owns the player. */
    internal suspend fun speakChunksAwait(
        chunks: List<String>,
        trace: LatencyToken?,
        allowed: () -> Boolean
    ): Result<Unit> {
        val epoch = speechEpoch.get()
        val current = { epoch == speechEpoch.get() && initialized && allowed() }
        VoiceLatency.recorder.mark(trace, LatencyStage.TTS_QUEUE_REQUEST)
        return synthesisMutex.withLock {
            VoiceLatency.recorder.mark(trace, LatencyStage.TTS_QUEUE_ACQUIRED)
            withContext(Dispatchers.IO) {
                playPcmSequence(chunks, 30_000L, current,
                    prepare = { text ->
                        VoiceLatency.recorder.mark(trace, LatencyStage.SYNTHESIS_BEGIN)
                        val generated = synthesize(text)
                        VoiceLatency.recorder.mark(trace, LatencyStage.SYNTHESIS_END,
                            reason = if (generated is Result.Error) LatencyReason.ERROR else LatencyReason.NONE)
                        generated
                    },
                    start = { audio ->
                        val started = if (current()) enqueue(audio, epoch, trace)
                            else Result.Error("Speech interrupted")
                        started to (audio.samples.size.toLong() * 1_000L / audio.sampleRate)
                    },
                    finish = { player.finishPcmPlayback() }
                )
            }.also {
                if (it.isSuccess) VoiceLatency.recorder.mark(trace, LatencyStage.PLAYBACK_COMPLETE,
                    source = LatencySource.PLAYBACK_WAIT_PROXY)
            }
        }
    }

    fun isInitialized(): Boolean = initialized

    fun stop() {
        speechEpoch.incrementAndGet()
        player.stop()
    }

    fun release() { releaseChecked() }

    @Synchronized
    fun releaseChecked(): Boolean {
        closeAttempted = true
        val ack = closeLatch.close {
            stop()
            tts?.release()
            tts = null
            initialized = false
            player.release()
            true
        }
        initialized = false
        com.unoone.agent.voice.SpeechNativeSafety.closed(this, ack)
        return ack
    }

    companion object {
        /** The espeak phoneme-table directory name placed alongside a Coqui (English) VITS model. */
        private const val ESPEAK_DATA_DIR = "espeak-ng-data"

        /**
         * True when the model folder ships an `espeak-ng-data/` directory (the Coqui English
         * frontend). False for MMS Indic models, which use the character frontend and need no
         * phoneme table. Pure/testable — does not touch the native runtime.
         */
        fun usesEspeakFrontend(modelDir: String): Boolean =
            File(modelDir, ESPEAK_DATA_DIR).let { it.exists() && it.isDirectory }
    }
}
