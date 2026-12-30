package com.unoone.agent.voice.stt

import android.content.Context
import com.unoone.agent.modelmanager.ModelManager
import com.unoone.agent.modelmanager.ModelType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest

/** Synchronous initializers retain their API; callers must initialize off the UI thread. */
internal object SpeechModelIntegrity {
    private data class CandidateScope(val root: File, val checkOwner: () -> Unit)
    private val candidateScope = ThreadLocal<CandidateScope?>()

    /** Lexical, thread-bound staging authority held only across synchronous native construction. */
    internal fun <T> withCandidate(root: File, checkOwner: () -> Unit, action: () -> T): T {
        check(candidateScope.get() == null)
        checkOwner()
        candidateScope.set(CandidateScope(root.canonicalFile, checkOwner))
        return try { action() } finally { candidateScope.remove() }
    }

    internal fun selectDescriptor(
        models: List<com.unoone.agent.modelmanager.ModelDescriptor>,
        root: File, dir: File, type: ModelType, expectedId: String?
    ) = models.singleOrNull {
        it.type == type && (expectedId == null || it.id == expectedId) &&
            File(root, it.folder).canonicalFile == dir.canonicalFile
    }

    internal fun selectRuntimeDescriptor(
        models: List<com.unoone.agent.modelmanager.ModelDescriptor>, root: File, dir: File,
        type: ModelType, expectedId: String?
    ) = selectDescriptor(models, root, dir, type, expectedId)
        ?: (if (type == ModelType.kws && expectedId == null)
            selectDescriptor(models, root, dir, ModelType.asr, "sherpa-asr-en") else null)

    fun requireVerified(context: Context, modelDir: String, type: ModelType, mode: SttMode? = null) {
        com.unoone.agent.voice.SpeechNativeSafety.requireSafe()
        check(com.unoone.agent.core.runtime.AgentRuntimeGate.isEnabled()) { "Agent disabled" }
        val manager = ModelManager(context)
        val root = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
        val dir = File(modelDir).canonicalFile
        // Language-pack aliases share ASR folders; select the canonical engine ID first.
        val expectedId = when (mode) {
            SttMode.TRANSDUCER -> "sherpa-asr-en"
            SttMode.OMNILINGUAL -> "sherpa-asr-indic"
            SttMode.WHISPER -> error("No verified Whisper descriptor installed")
            null -> null
        }
        val descriptor = manager.speechDescriptorAt(dir, type, expectedId)
            ?: (if (type == ModelType.kws && expectedId == null)
                manager.speechDescriptorAt(dir, ModelType.asr, "sherpa-asr-en") else null)
            ?: error("Speech folder is not an exact verified legacy, active or sealed candidate descriptor")
        val candidate = candidateScope.get()
        if (candidate != null && candidate.root == dir) candidate.checkOwner()
        else check(manager.resolvedSpeechFolder(descriptor.id)?.canonicalFile == dir) {
            "Unactivated speech stage has no lifecycle owner"
        }
        check(manager.verifySpeechRoot(descriptor, dir)) { "Speech integrity rejected" }
        // Hashing can be slow: the lexical owner carries fresh native admission, not just
        // an earlier successful check. Recheck after the last filesystem operation.
        if (candidate != null && candidate.root == dir) candidate.checkOwner()
        com.unoone.agent.voice.SpeechNativeSafety.requireSafe()
        check(com.unoone.agent.core.runtime.AgentRuntimeGate.isEnabled()) { "Agent disabled" }
    }
}
