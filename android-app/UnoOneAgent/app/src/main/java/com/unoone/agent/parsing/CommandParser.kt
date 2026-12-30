package com.unoone.agent.parsing

import com.unoone.agent.accessibilitycontrol.AccessibilityControl
import com.unoone.agent.core.interfaces.ICommandParser
import com.unoone.agent.core.agent.SafetyVerdict
import com.unoone.agent.core.model.BrainModelSpec
import com.unoone.agent.core.model.ExclusiveBrainLeaseState
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.model.ToolCall
import com.unoone.agent.core.util.InputSanitizer
import com.unoone.agent.localbrain.ContextSnapshot
import com.unoone.agent.localbrain.LocalBrain
import com.unoone.agent.localbrain.RuleBasedParser
import com.unoone.agent.memory.MemoryModule
import com.unoone.agent.phonecontrol.OcrControl
import com.unoone.agent.storage.dao.NoteDao
import com.unoone.agent.storage.dao.SkillDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import com.unoone.agent.ConversationSession
import kotlin.coroutines.coroutineContext

/**
 * Parses user input into structured [ToolCall]s.
 *
 * - [RuleBasedParser] is always tried first: it is fast, deterministic, and works offline.
 * - If no rule matches and Gemma 4 is loaded by the phone-agent mode, the input and enriched context
 *   are sent to [LocalBrain].
 * - When Gemma is exclusively leased to Secure Browser, rules remain available but phone-agent LLM
 *   planning stays intentionally unavailable. [isModelLoaded] still reports occupied so the
 *   orchestrator does not misclassify the lease as a crash and self-heal a second model copy.
 */
class CommandParser(
    private val localBrain: LocalBrain = LocalBrain(),
    private val accessibilityControl: AccessibilityControl? = null,
    private val ocrControl: OcrControl? = null,
    private val memoryModule: MemoryModule? = null,
    private val noteDao: NoteDao? = null,
    private val skillDao: SkillDao? = null,
    /**
     * Supplies the user's currently selected voice/TTS language code so the planner can keep its
     * reply in the user's language. Defaults to no language; the orchestrator wires it to the
     * `unoone_settings`/`voice_language` preference. Pure provider so the parser stays free of
     * Android-context dependencies.
     */
    private val voiceLanguageProvider: () -> String = { "" }
) : ICommandParser {

    /**
     * Conversation-recall hook, wired by the orchestrator to the on-device turn store. Called with
     * the run's thread id immediately before a snapshot/planning or chat inference; returns the
     * bounded turn history (oldest→newest). Null or a threadless run yields an empty list, so every
     * existing call site is unchanged.
     */
    var conversationRecallProvider: (suspend (threadId: String, limit: Int) -> List<String>)? = null
    // 2026-12-22 memory audit U3: owner-remembered facts ride the PLANNER prompt too —
    // a fact that matters for an action must reach the action lane, not only chat answers.
    var ownerFactsProvider: (suspend (command: String) -> List<String>)? = null

    /**
     * Notification-intake hook (read-only, user-granted listener access), wired by the
     * orchestrator to the bounded encrypted notification store. Returns the most recent
     * events as data so plans never have to invent what arrived. Null/ungranted = empty.
     */
    var notificationRecallProvider: (suspend (limit: Int) -> List<String>)? = null

    /** Bounded intake slice rendered into snapshots (E2B-sized, like thread recall). */
    private val NOTIFICATION_RECALL_LIMIT = 8

    /**
     * Pending-task briefing leg, wired by the orchestrator to the ledger store. Returns the
     * FENCED "[PRIOR-SESSION TASKS …]" block (untrusted reference data, never instructions —
     * the desktop outcome-ledger protocol) or "" for none. It rides head-of-prompt memory,
     * never after the user request.
     */
    var resumeLedgerProvider: (suspend () -> String)? = null

    /**
     * 2026-11-14 p28 awareness leg: approximate coarse location, resolved only when the owner
     * granted the system location permission. Null/ungranted/unresolvable = empty (never a guess).
     */
    var locationProvider: (suspend () -> String)? = null

    /** Autonomy handoff: opens the device location settings; true when the page actually opened. */
    var openLocationSettings: (suspend () -> Boolean)? = null

    /** p28: per-app integration grants from the Your-apps manager ("pkg=read"/"pkg=read+write"). */
    var appGrantProvider: (suspend () -> List<String>)? = null

    override fun parse(text: String): ToolCall? = RuleBasedParser.parse(text)

    override suspend fun parseAsync(
        text: String,
        recentCommands: List<String>,
        lastToolResult: String
    ): ToolCall? = parseAsyncWithProvenance(text, recentCommands, lastToolResult).toolCallOrNull()

    suspend fun parseAsyncWithProvenance(
        text: String,
        recentCommands: List<String>,
        lastToolResult: String
    ): ParseOutcome {
        val ruleResult = RuleBasedParser.parse(text)
        if (ruleResult != null) return ParseOutcome.Rule(ruleResult)

        if (localBrain.isModelLoaded()) {
            val snapshot = buildContextSnapshot(text, recentCommands, lastToolResult)
            val inferenceResult = localBrain.runInference(text, snapshot)
            if (inferenceResult is Result.Success) return ParseOutcome.Llm(inferenceResult.data)
        }
        return ParseOutcome.None
    }

    suspend fun parseStreamingWithProvenance(
        text: String,
        recentCommands: List<String>,
        lastToolResult: String,
        onDelta: (String) -> Unit
    ): ParseOutcome {
        val ruleResult = RuleBasedParser.parse(text)
        if (ruleResult != null) return ParseOutcome.Rule(ruleResult)

        if (localBrain.isModelLoaded()) {
            val snapshot = buildContextSnapshot(text, recentCommands, lastToolResult)
            val inferenceResult = localBrain.runInferenceStreaming(text, snapshot, onDelta)
            if (inferenceResult is Result.Success) return ParseOutcome.Llm(inferenceResult.data)
        }
        return ParseOutcome.None
    }

    suspend fun planNext(prevTool: String, observation: String): Result<ToolCall> =
        localBrain.planNext(prevTool, observation)

    suspend fun judgeSafety(toolName: String, argsJson: String, inputText: String): Result<SafetyVerdict> =
        localBrain.judgeSafety(toolName, argsJson, inputText)

    /**
     * CHAT lane: one conversational inference on a dedicated tool-less conversation. The caller
     * ([com.unoone.agent.AgentOrchestrator]) only invokes this for question-shaped, action-free
     * input; on any Error/blank answer it falls back to the agent pipeline. Device-time verified.
     */
    suspend fun chat(text: String, recentTurns: List<String> = emptyList(),
                     recentNotifications: List<String> = emptyList(), ownerFacts: List<String> = emptyList()): Result<String> {
        // p28 awareness: the verified clock rides every chat turn; location only when granted.
        val clock = chatClockLine()
        val location = try { locationProvider?.invoke().orEmpty() } catch (e: Exception) {
            android.util.Log.d("UnoOneLoc", "locationProvider threw: ${e.javaClass.simpleName}: ${e.message}")
            ""
        }
        android.util.Log.d("UnoOneLoc", "chat locationLine=[${location.take(60)}] clock=[${clock.take(40)}]")
        // 2026-11-14 owner autonomy law: a location-shaped question with no available answer never
        // dead-ends in "I can't locate you" — it opens the device location settings directly.
        if (location.isBlank() && locationIntentPattern.containsMatchIn(text)) {
            val opened = try { openLocationSettings?.invoke() ?: false } catch (_: Exception) { false }
            return Result.Success(
                if (opened) "Location isn't available right now — I've opened your device location settings. Turn location on and ask me again."
                else "Location isn't available right now. Turn location on in your phone settings and ask me again."
            )
        }
        return localBrain.chat(text, voiceLanguageProvider(), recentTurns, recentNotifications, clock, location, ownerFacts)
    }

    private val locationIntentPattern = Regex(
        "(?i)\\b(where\\s+am\\s+i|my\\s+(current\\s+)?location|am\\s+i\\s+near|nearby\\s+me|my\\s+area|my\\s+city|where\\s+do\\s+i)\\b"
    )

    /** Live device clock as a prompt-ready line (p28). Never cached; empty on any failure. */
    private fun chatClockLine(): String = try {
        val now = java.time.ZonedDateTime.now()
        val date = now.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy"))
        val time = now.format(java.time.format.DateTimeFormatter.ofPattern("h:mm a"))
        "$date, $time (${now.zone.id}, UTC${now.offset})"
    } catch (_: Exception) { "" }

    /** Learned from use: worked examples from the owner's own history for this request. */
    @Volatile
    var usageExamplesProvider: (suspend (command: String) -> List<String>)? = null

    suspend fun judgeYesNo(question: String): Result<String> = localBrain.judgeYesNo(question)

    suspend fun describeSceneWithVision(imageBytes: ByteArray, aspect: String): Result<String> =
        localBrain.describeSceneWithVision(imageBytes, aspect)

    /** Direct, read-only model probe that deliberately bypasses deterministic command rules. */
    suspend fun planModelOnly(text: String): Result<ToolCall> {
        if (!localBrain.isModelLoaded()) return Result.Error("Gemma model not loaded")
        return localBrain.runInference(text, ContextSnapshot())
    }

    override fun sanitizeAndParse(rawInput: String): ToolCall? {
        val sanitized = InputSanitizer.sanitize(rawInput)
        if (sanitized.isBlank()) return null
        return parse(sanitized)
    }

    /**
     * Reports model availability to orchestration and lifecycle code.
     *
     * An external lease counts as intentionally occupied, preventing the normal self-heal path from
     * loading another Gemma engine. Actual phone-agent inference methods still check
     * [localBrain.isModelLoaded] directly and therefore never call the browser-owned conversation.
     */
    override fun isModelLoaded(): Boolean =
        localBrain.isModelLoaded() || ExclusiveBrainLeaseState.isActive()

    fun loadedProfile(): BrainModelSpec? = localBrain.loadedProfile()

    fun activeBackend(): String = localBrain.activeBackend()

    fun lastLoadError(): String = localBrain.lastLoadError()

    suspend fun loadModel(modelPath: String): Result<Unit> = localBrain.loadModel(modelPath)

    suspend fun loadModel(modelPath: String, spec: BrainModelSpec,
        ownerToken: String = com.unoone.agent.core.model.E4bRuntimeCoordinator.PHONE_OWNER): Result<Unit> =
        localBrain.loadModel(modelPath, spec, ownerToken)

    suspend fun unloadModel() = localBrain.unloadModel()

    fun cancelModelInference(reason: String) = localBrain.cancelInference(reason)

    internal suspend fun buildContextSnapshot(
        command: String,
        recentCommands: List<String>,
        lastToolResult: String
    ): ContextSnapshot = withContext(Dispatchers.Default) {
        val currentContext = accessibilityControl?.getCurrentContext() ?: ""
        val packageName = currentContext.substringBefore("/").ifBlank { "" }
        val activityName = currentContext.substringAfter("/", "").ifBlank { "" }

        // Privacy + latency guard (A5): only grab accessibility screen text + OCR when the command
        // actually references on-screen content. A non-screen command ("explain god", "draft an
        // email", "search my notes") gets an empty visibleText/ocrText instead of needlessly
        // reading the screen. Conservative: [ScreenReference] returns true whenever uncertain, so a
        // screen-dependent plan is never starved of the screen text it needs. The cheap foreground
        // package/activity above is always gathered (it is not screen text).
        val screenRelevant = com.unoone.agent.core.agent.ScreenReference.isScreenReferencing(command)
        val visibleText = if (screenRelevant) {
            accessibilityControl?.captureScreenText()
                ?.let { if (it is Result.Success) it.data.take(2_000) else "" } ?: ""
        } else {
            ""
        }

        val ocrText = if (screenRelevant && visibleText.isBlank()) {
            try {
                ocrControl?.recognizeScreen()
                    ?.let { if (it is Result.Success) it.data.take(1_000) else "" }
                    ?: ""
            } catch (_: Exception) {
                ""
            }
        } else {
            ""
        }

        val memoryContext = try {
            memoryModule?.getRelevantContext(command) ?: ""
        } catch (_: Exception) {
            ""
        }

        // Pending-task briefing leg (fenced, untrusted reference data — never instructions).
        // Bounded upstream; failures drop the leg exactly like every other context source.
        val ledgerBlock = try {
            resumeLedgerProvider?.invoke().orEmpty()
        } catch (_: Exception) {
            ""
        }
        // 2026-12-22 U3: what the owner asked UnoOne to remember shapes planning as well —
        // remembered sentences ride the same fenced memory slot ("remembered: ..."), data only.
        val ownerFactBlock = try {
            ownerFactsProvider?.invoke(command).orEmpty().take(5)
                .joinToString("\n") { fact -> "remembered: ${fact.take(180)}" }
        } catch (_: Exception) {
            ""
        }
        // Final review P2-5: the downstream slot truncates from the END (take(memoryChars)), so
        // order and per-block caps matter — the ledger and owner facts must survive a long
        // memory context, never be silently cut out. The ledger leads, facts follow, the
        // open-ended memory module takes what remains.
        fun joinBounded(ledger: String, facts: String, memory: String, total: Int): String {
            var left = total
            val parts = mutableListOf<String>()
            for ((part, reserve) in listOf(ledger to 700, facts to 900, memory to 0)) {
                if (part.isBlank()) continue
                val cap = if (reserve == 0) left else minOf(reserve, left)
                val bounded = if (cap in 1 until part.length) part.take(cap) else part.take(maxOf(cap, 0))
                if (bounded.isBlank()) break
                left -= bounded.length + 1
                parts.add(bounded)
            }
            return parts.joinToString("\n")
        }
        val memoryWithLedger = joinBounded(ledgerBlock, ownerFactBlock, memoryContext, 4_000)

        val recentNotes = try {
            noteDao?.recent(5)
                ?.map { note -> if (note.title.isNotBlank()) note.title else note.content.take(40) }
                ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        val activeSkills = try {
            skillDao?.getEnabled()?.first()?.map { it.name } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        // Conversation recall (thread continuity): the bounded turn history of the ongoing chat
        // thread this run belongs to ([ConversationSession]), if any. Best-effort — any failure
        // simply drops continuity, exactly like the other context sources above.
        val recentTurns = try {
            val threadId = coroutineContext[ConversationSession]?.threadId.orEmpty()
                .takeIf { it.isNotBlank() }
            if (threadId == null) emptyList()
            else conversationRecallProvider?.invoke(threadId, 40) ?: emptyList() // 2026-12-22 U1: same widened window as the chat lane
        } catch (_: Exception) {
            emptyList()
        }

        // Notification intake (read-only, user-granted): bounded recent events as data.
        val notificationEvents = try {
            notificationRecallProvider?.invoke(NOTIFICATION_RECALL_LIMIT) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }

        // p28 awareness legs: verified fresh per turn, never cached.
        val clockLine = chatClockLine()
        val locationLine = try { locationProvider?.invoke().orEmpty() } catch (_: Exception) { "" }
        val appGrants = try {
            appGrantProvider?.invoke().orEmpty()
        } catch (_: Exception) {
            emptyList()
        }

        ContextSnapshot(
            currentPackage = packageName,
            currentActivity = activityName,
            visibleText = visibleText,
            ocrText = ocrText,
            recentNotes = recentNotes,
            userMemory = memoryWithLedger,
            learnedExamples = try { usageExamplesProvider?.invoke(command).orEmpty() } catch (_: Exception) { emptyList() },
            activeSkills = activeSkills,
            recentCommands = recentCommands,
            recentTurns = recentTurns,
            notificationEvents = notificationEvents,
            lastToolResult = lastToolResult,
            voiceLanguage = voiceLanguageProvider(),
            clockLine = clockLine,
            locationLine = locationLine,
            appGrants = appGrants
        )
    }
}
