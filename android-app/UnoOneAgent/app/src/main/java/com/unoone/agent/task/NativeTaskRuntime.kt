package com.unoone.agent.task

import com.unoone.agent.core.latency.*
import com.unoone.agent.voice.VoiceLatency
import android.content.Context
import com.unoone.agent.distribution.DistributionPolicy
import com.unoone.agent.AgentOrchestrator
import com.unoone.agent.core.model.InputType
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.model.ExclusiveBrainLeaseState
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.core.task.*
import com.unoone.agent.storage.dao.NoteDao
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.util.UUID

/** Exact native tool+arguments binding. Neither a model-chosen tool nor changed arguments inherit a grant. */
object TaskToolAuthorization {
    /**
     * 2026-12-20 owner universal cure ("it needs web bound approval" for "where is assam", voice
     * and text alike): tools whose effect is a pure READ — notes/calendar/contacts lookups, a
     * spoken reply, a web QUESTION the owner already consents to via posture/reader, or merely
     * making a visible app the foreground — carry no device or account WRITE. Their arguments are
     * chosen by the brain at plan time, so the exact tool+arguments hash that gates writes cannot
     * exist at admission; every MODEL-PLANNED call of this class used to dead-end on a false
     * "Needs approval". A read-class call is granted by CLASS at admission ([readClassHandle]);
     * the full safety pipeline (permissions → risk → block → confirm → executor honesty) still
     * applies to every call, and every write or other side effect keeps the exact binding.
     * Model- and phrase-agnostic: no keyword lists, no lane or model branches.
     */
    val READ_CLASS: Set<String> = setOf(
        "search_notes", "summarize_text", "speak_response", "web_search", "web_research",
        "open_app", "open_chrome", "open_calendar", "check_calendar", "check_calendar_conflict",
        "resolve_contact",
    )

    fun isReadClass(tool: String): Boolean = tool in READ_CLASS
    fun readClassHandle(tool: String): String = "read-class:$tool"

    fun handle(call: com.unoone.agent.core.model.ToolCall): String {
        if (call.tool in READ_CLASS) return readClassHandle(call.tool)
        fun canonical(value: kotlinx.serialization.json.JsonElement): String = when (value) {
            is kotlinx.serialization.json.JsonObject -> value.entries.sortedBy { it.key }
                .joinToString(prefix = "{", postfix = "}") { kotlinx.serialization.json.JsonPrimitive(it.key).toString() + ":" + canonical(it.value) }
            is kotlinx.serialization.json.JsonArray -> value.joinToString(prefix = "[", postfix = "]") { canonical(it) }
            else -> value.toString()
        }
        val bytes = (call.tool + "\n" + canonical(call.args)).toByteArray(Charsets.UTF_8)
        return "tool-sha256:" + java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

class TaskScopePreparingException : IllegalStateException("Stored skill scopes are preparing; retry shortly")

/** Output is memory-only and keyed by receipt, never stored in the metadata journal. */
data class NativeTaskOutput(val result: TaskResult, val text: String, val answerHandled: Boolean = false)

class NativeTaskRuntime(context: Context, private val orchestrator: AgentOrchestrator,
    private val notes: NoteDao) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val journal = TaskJournalStore(context)
    private val historyLock = Any()
    private val clearedTaskIds = mutableSetOf<TaskId>()
    val recoveredTasks get() = journal.recoveredTasks
    val journalHealth get() = journal.health
    private val output = MutableStateFlow<Map<TaskId, NativeTaskOutput>>(emptyMap())
    val results: StateFlow<Map<TaskId, NativeTaskOutput>> = output.asStateFlow()
    private data class PersonalCall(val prompt: String, val check: () -> Unit)
    private data class NoteCall(val database: com.unoone.agent.storage.db.UnoOneDatabase,
        val review: com.unoone.agent.conversation.NoteNativeReview, val check: () -> Unit)
    private val noteSave = WorkerKind("reviewed-note-save")
    private val noteCalls = java.util.concurrent.ConcurrentHashMap<String, NoteCall>()
    private val personal = WorkerKind("personal-conversation")
    private val personalCalls = java.util.concurrent.ConcurrentHashMap<String, PersonalCall>()
    private val commandIngresses = java.util.concurrent.ConcurrentHashMap<String, NativeCommandIngress>()
    private val commandAuthorities = java.util.concurrent.ConcurrentHashMap<String, NativeCommandAuthority>()
    private val command = WorkerKind("command")
    private val voice = WorkerKind("command-voice")
    private val search = WorkerKind("notes-search")
    private val draft = WorkerKind("draft")
    private val preparation = WorkerKind("preparation")
    private val voiceNative = WorkerKind("voice-native-frozen")
    private val voiceChat = WorkerKind("voice-conversation-only")
    private val voicePurposes = java.util.concurrent.ConcurrentHashMap<String, com.unoone.agent.core.voice.NativeVoicePurpose>()
    private val owl = WorkerKind("owl-screen")
    private val owlRequests = java.util.concurrent.ConcurrentHashMap<String, Pair<com.unoone.agent.owl.OwlTaskConsent, List<com.unoone.agent.NativeDeviceGoal>>>()
    private val personalFamily = com.unoone.agent.personal.PersonalTaskFamily { ctx, prompt ->
        ProcessTaskResources.model.withLease(ctx.taskId, ctx::checkActive) {
            ctx.checkActive(); if (ExclusiveBrainLeaseState.isActive()) throw TaskModelBusy()
            (orchestrator.chatForTask(prompt) as? Result.Success)?.data ?: error("Local model unavailable")
        }
    }
    val workflowFences get() = journal.operationFences()
    /** Called only after native duplication-risk review; never an effect or success grant. */
    fun acknowledgeWorkflowRetry(operations: Set<String>, expectedGlobalGeneration: Long): Boolean = synchronized(historyLock) {
        if (!AgentRuntimeGate.isEnabled() || GlobalTaskCancellation.generation != expectedGlobalGeneration ||
            ProcessTaskResources.ui.owner() != null) return@synchronized false
        runCatching { journal.acknowledgeWorkflowRetry(operations); true }.getOrDefault(false)
    }
    /** UI/composition-root entry; returns admission without waiting inside another worker. */
    val coordinator = TaskCoordinator(listOf(
        WorkerRegistration(noteSave, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            val call = noteCalls.remove(ctx.instruction)
                ?: return@NativeTaskWorker finish(ctx,TaskResult(TaskOutcome.NEEDS_USER),"Note review expired")
            fun active() { ctx.checkActive(); call.check() }
            active(); ctx.beforeAction(TaskCapability.LOCAL_WRITE)
            val id = com.unoone.agent.conversation.ReviewedNoteStore.save(call.database,call.review,::active)
            active()
            finish(ctx,TaskResult(TaskOutcome.RESPONDED),"Note saved locally and read back. Note ID: $id. Not a reminder or delivered action.")
        }),
        WorkerRegistration(personal, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            val call = personalCalls.remove(ctx.instruction)
                ?: return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), "Personal review expired")
            fun active() { ctx.checkActive(); call.check() }
            active()
            val response = ProcessTaskResources.model.withLease(ctx.taskId, ::active) {
                active(); if (ExclusiveBrainLeaseState.isActive()) throw TaskModelBusy()
                ctx.beforeModelCall()
                orchestrator.chatForTask(call.prompt)
            }
            active()
            val text = (response as? Result.Success)?.data
                ?: return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.UNVERIFIED), "Local model unavailable; no response verified")
            require(text.toByteArray().size <= 3800) { "Personal response exceeds review bound" }
            finish(ctx, TaskResult(TaskOutcome.RESPONDED), text)
        }),
        WorkerRegistration(voiceNative, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            if (!DistributionPolicy.allowsDeviceAutomation(context))
                return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), DistributionPolicy.RESTRICTED_REASON)
            val purpose = voicePurposes.remove(ctx.instruction)
                ?: return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), "Voice scope expired")
            com.unoone.agent.voice.VoiceService.beginForegroundTask()
            try {
            journal.record(ctx.taskId, ReceiptStage.PREPARED)
            val trace = com.unoone.agent.voice.VoiceLatency.recorder.forRequest(purpose.requestId)
            com.unoone.agent.voice.VoiceLatency.recorder.bindRequest(ctx.taskId.value, trace)
            com.unoone.agent.voice.VoiceLatency.recorder.mark(trace, com.unoone.agent.core.latency.LatencyStage.WORKER_START)
            val result = withContext(NativeTaskExecution(ctx, journal) + com.unoone.agent.VoiceTraceContext(trace)) {
                ProcessTaskResources.ui.withLease(ctx.taskId, ctx::checkActive) {
                    withTaskUiOwnership(ctx) { orchestrator.executeVoicePurpose(purpose) }
                }
            }
            finish(ctx, result.result, result.text)
            } finally { com.unoone.agent.voice.VoiceService.endForegroundTask() }
        }),
        WorkerRegistration(voiceChat, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            val trace = workerTrace(ctx)
            val result = withContext(NativeTaskExecution(ctx, journal) + CurrentLatencyContext(trace)) { orchestrator.executeVoiceConversation(ctx.instruction) }
            finish(ctx, result.result, result.text)
        }),
        WorkerRegistration(owl, WorkerLane.INTERACTIVE, NativeTaskWorker { ctx ->
            if (!DistributionPolicy.allowsDeviceAutomation(context))
                return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), DistributionPolicy.RESTRICTED_REASON)
            val request = owlRequests.remove(ctx.instruction)
                ?: return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), "Consent expired")
            com.unoone.agent.voice.VoiceService.beginForegroundTask()
            try {
                journal.record(ctx.taskId, ReceiptStage.PREPARED)
                val trace = com.unoone.agent.voice.VoiceLatency.recorder.forRequest(ctx.instruction)
                com.unoone.agent.voice.VoiceLatency.recorder.bindRequest(ctx.taskId.value, trace)
                com.unoone.agent.voice.VoiceLatency.recorder.mark(trace, com.unoone.agent.core.latency.LatencyStage.WORKER_START)
                val outcome = withContext(NativeTaskExecution(ctx, journal) + com.unoone.agent.VoiceTraceContext(trace)) {
                    val execution = requireNotNull(currentCoroutineContext()[NativeTaskExecution])
                    fun checkApproval() { request.first.checkApproval(); ctx.checkActive() }
                    ProcessTaskResources.ui.withLease(ctx.taskId, ::checkApproval) {
                        fun checkOwned() {
                            checkApproval()
                            check(ProcessTaskResources.ui.owner() == ctx.taskId) { "Owl UI ownership revoked" }
                            check(com.unoone.agent.phonecontrol.ScreenshotCapture.hasPermission()) { "Owl capture permission revoked" }
                            check(com.unoone.agent.accessibilitycontrol.UnoOneAccessibilityService.getInstance() != null) { "Owl accessibility unavailable" }
                            check(orchestrator.isLlmLoaded() &&
                                orchestrator.loadedBrainProfile()?.supports(com.unoone.agent.core.model.BrainCapability.DEVICE_CONTROL) == true) {
                                "Resident device-control brain required before navigation"
                            }
                        }
                        withTaskUiOwnership(ctx) { com.unoone.agent.owl.runApprovedOwlStart(
                            ownPractice = request.first.packageName == context.packageName,
                            checkActive = ::checkOwned,
                            beforeLaunch = { execution.beforeEffect(TaskCapability.UI_WRITE) },
                            launch = {
                                context.startActivity(android.content.Intent(context, com.unoone.agent.owl.OwlPracticeActivity::class.java)
                                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                            }
                        ) { orchestrator.runOwlTask(request.first, request.second) } }
                    }
                }
                val result = deviceTaskResult(outcome.status, com.unoone.agent.NativeDeviceGoal.Sequence(request.second))
                finish(ctx, result, deviceTaskReport(result, outcome.reason))
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), "Owl stopped: capture/model/scope check failed; no replay") }
            finally { com.unoone.agent.voice.VoiceService.endForegroundTask() }
        }),
        WorkerRegistration(preparation, WorkerLane.BACKGROUND, NativeTaskWorker { ctx ->
            val payload = org.json.JSONObject(ctx.instruction)
            val children = listOf(
                ChildRequest(RequestId(UUID.randomUUID().toString()), search, payload.getString("query"),
                    TaskScope(setOf(TaskCapability.LOCAL_READ))),
                ChildRequest(RequestId(UUID.randomUUID().toString()), draft, payload.getString("draft"),
                    TaskScope(setOf(TaskCapability.MODEL)))
            )
            for (child in children) {
                ctx.checkActive()
                if (ctx.delegate(child) is Admission.Rejected)
                    return@NativeTaskWorker WorkerResult.Finished(TaskResult(TaskOutcome.FAILED, TaskReason.CHILD_FAILED))
            }
            // Distinct outputs: draft is not grounded in the sibling's notes, and neither is web research.
            WorkerResult.WaitingForChildren
        }),
        WorkerRegistration(command, WorkerLane.INTERACTIVE, NativeTaskWorker { runCommand(it, InputType.TEXT) }),
        WorkerRegistration(voice, WorkerLane.INTERACTIVE, NativeTaskWorker { runCommand(it, InputType.VOICE) }),
        WorkerRegistration(search, WorkerLane.BACKGROUND, NativeTaskWorker { ctx ->
            ctx.beforeAction(TaskCapability.LOCAL_READ)
            val matches = withContext(Dispatchers.IO) { notes.searchBounded(ctx.instruction.trim()) }
            ctx.checkActive()
            finish(ctx, TaskResult(TaskOutcome.RESPONDED), boundedTaskText(matches.asSequence().flatMap { sequenceOf(it.title, "\n", it.content, "\n\n") }))
        }),
        WorkerRegistration(draft, WorkerLane.BACKGROUND, NativeTaskWorker { ctx ->
            if (ExclusiveBrainLeaseState.isActive())
                return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), "Local model is in use; retry after the current owner releases it.")
            val request = try { DraftRequest.decode(ctx.instruction) }
                catch (_: Exception) { return@NativeTaskWorker finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), "Invalid native draft request; no draft verified.") }
            val execution = DraftQualityGate.execute(request) { prompt, phrases ->
                ProcessTaskResources.model.withLease(ctx.taskId, ctx::checkActive) {
                    if (ExclusiveBrainLeaseState.isActive()) Result.Error("MODEL_BUSY", TaskModelBusy())
                    else {
                        ctx.beforeModelCall()
                        orchestrator.chatForTask(prompt, phrases)
                    }
                }
            }
            ctx.checkActive()
            val checks = execution.attempts.mapIndexed { index, attempt ->
                "Attempt ${index + 1}: ${attempt.checks.metadata()}"
            }.joinToString("\n")
            val status = if (execution.outcome == TaskOutcome.RESPONDED) "Draft (facts unverified):"
                else "Unverified draft — needs user review. Exact checks failed or model unavailable:"
            finish(ctx, TaskResult(execution.outcome), "$checks\n$status\n${execution.last?.text.orEmpty()}")
        })
    ) + personalFamily.registrations(), scope)
    val tasks = coordinator.tasks
    init {
        scope.launch(Dispatchers.IO) {
            val last = mutableMapOf<TaskId, TaskSummary>()
            tasks.collect { summaries ->
                summaries.forEach { summary ->
                    if (last[summary.id] != summary) {
                        synchronized(historyLock) {
                        if (summary.id !in clearedTaskIds) try {
                            journal.recordSummary(summary)
                            last[summary.id] = summary
                        } catch (_: Exception) { /* journal health stays failed; synchronous intents fail closed */ }
                        }
                    }
                }
                last.keys.retainAll(summaries.map { it.id }.toSet())
            }
        }
    }
    // AgentOrchestrator's existing global-stop registration revokes this coordinator first,
    // then performs its native teardown. Do not register a second generation increment here.

    private fun workerTrace(ctx: TaskContext): LatencyToken? {
        val trace = ctx.requestId?.let { VoiceLatency.recorder.forRequest(it.value) }
        VoiceLatency.recorder.bindRequest(ctx.taskId.value, trace)
        VoiceLatency.recorder.mark(trace, LatencyStage.WORKER_START)
        return trace
    }
    private suspend fun runCommand(ctx: TaskContext, type: InputType): WorkerResult {
        if (!DistributionPolicy.admits(ctx.scope))
            return finish(ctx, TaskResult(TaskOutcome.NEEDS_USER), DistributionPolicy.RESTRICTED_REASON)
        com.unoone.agent.voice.VoiceService.beginForegroundTask()
        try {
            journal.record(ctx.taskId, ReceiptStage.PREPARED)
            val trace = workerTrace(ctx)
            // Missing provenance is an admission defect, NEVER evidence of foreground authority.
            val provenance = checkNotNull(ctx.requestId?.value?.let(commandAuthorities::get)) {
                "Native command provenance missing; fresh admission required"
            }
            val ingress = orchestrator.resolveCommandIngress(
                checkNotNull(ctx.requestId?.value?.let(commandIngresses::get))).forExecution(ctx.taskId.value)
            ctx.checkActive()
            val result = withContext(NativeTaskExecution(ctx, journal) + CurrentLatencyContext(trace) + provenance + ingress) {
                ProcessTaskResources.ui.withLease(ctx.taskId, ctx::checkActive) {
                    orchestrator.executeAcceptedTask(ctx, type)
                }
            }
            return finish(ctx, result.result, result.text, result.answerHandled)
        } finally {
            com.unoone.agent.voice.VoiceService.endForegroundTask()
        }
    }
    internal suspend fun <T> withTaskUiOwnership(ctx: TaskContext, block: suspend () -> T): T {
        ctx.checkActive()
        check(ProcessTaskResources.ui.owner() == ctx.taskId)
        ctx.checkActive()
        return block()
    }
    suspend fun submitVoicePurpose(purpose: com.unoone.agent.core.voice.NativeVoicePurpose,
        trace: LatencyToken? = null, callerJob: Job? = null): Admission {
        // Capture the submitting route before any preparation/admission. Never the runtime scope.
        val authority = NativeCommandAuthority(false, callerJob ?: currentCoroutineContext()[Job])
        currentCoroutineContext().ensureActive()
        val generation = coordinator.captureGeneration()
        if (purpose.captureGlobalGeneration != GlobalTaskCancellation.generation) return Admission.Rejected(RejectionReason.CLOSED)
        VoiceLatency.recorder.bindRequest(purpose.requestId, trace)
        voicePurposes[purpose.requestId] = purpose
        val admission = submit(voiceNative, purpose.requestId,
            TaskScope(setOf(TaskCapability.UI_READ, TaskCapability.UI_WRITE), purpose.steps.map { it.app.packageName }.toSet()), TaskSource.VOICE, generation, trace,
            purpose.captureGlobalGeneration, authority)
        if (admission is Admission.Rejected) voicePurposes.remove(purpose.requestId)
        if (admission is Admission.Accepted) scope.launch { try { coordinator.await(admission.taskId) } finally { voicePurposes.remove(purpose.requestId) } }
        return admission
    }
    suspend fun submitVoiceOwl(review: com.unoone.agent.core.voice.VoiceTaskReview,
        trace: LatencyToken? = null, callerJob: Job? = null): Admission {
        val authority = NativeCommandAuthority(false, callerJob ?: currentCoroutineContext()[Job])
        currentCoroutineContext().ensureActive()
        if (!DistributionPolicy.allowsDeviceAutomation()) return Admission.Rejected(RejectionReason.CLOSED)
        val purpose = review.purpose
        val generation = coordinator.captureGeneration()
        if (purpose.captureGlobalGeneration != GlobalTaskCancellation.generation || !AgentRuntimeGate.isEnabled() || journal.health != "HEALTHY") return Admission.Rejected(RejectionReason.CLOSED)
        if (!com.unoone.agent.VoicePurposeAdapter.owlSupported(purpose)) return Admission.Rejected(RejectionReason.INVALID_REQUEST)
        val pkg = purpose.steps.first().app.packageName
        val consent = com.unoone.agent.owl.OwlTaskConsent(pkg, "Reviewed voice scope " + purpose.digest, review.maxSteps, review.maxSeconds, purpose.captureGlobalGeneration)
        val key = purpose.requestId
        VoiceLatency.recorder.bindRequest(key, trace)
        VoiceLatency.recorder.mark(trace, LatencyStage.TASK_ENQUEUED)
        owlRequests[key] = consent to com.unoone.agent.VoicePurposeAdapter.goals(purpose)
        // Validity closes the admission-before-bind race; binding revokes synchronously on Close.
        commandAuthorities[key] = authority
        val admission = coordinator.submit(TaskRequest(RequestId(key), owl, key,
            TaskScope(setOf(TaskCapability.UI_READ, TaskCapability.UI_WRITE, TaskCapability.MODEL), setOf(pkg)), generation,
            TaskSource.VOICE, TaskPriority.INTERACTIVE, TaskBudget(review.maxSeconds * 1000L, actions = 128, modelCalls = review.maxSteps)),
            admissionValid = { authority.isActive && AgentRuntimeGate.isEnabled() &&
                DistributionPolicy.allowsDeviceAutomation() && purpose.captureGlobalGeneration == GlobalTaskCancellation.generation })
        if (admission is Admission.Accepted) {
            authority.bind(admission.taskId) { cancelTask(it) }
            // Keep cancellation registered until terminal, not merely until submit/await exits.
            scope.launch {
                try { coordinator.await(admission.taskId) }
                finally { owlRequests.remove(key); commandAuthorities.remove(key)?.close() }
            }
        } else { owlRequests.remove(key); commandAuthorities.remove(key)?.close() }
        return admission
    }
    private fun finish(ctx: TaskContext, result: TaskResult, text: String, answerHandled: Boolean = false): WorkerResult {
        val trace = com.unoone.agent.voice.VoiceLatency.recorder.forRequest(ctx.taskId.value)
        com.unoone.agent.voice.VoiceLatency.recorder.mark(trace, com.unoone.agent.core.latency.LatencyStage.RESULT_READY)
        val bounded = boundedTaskText(sequenceOf(text))
        // Only bounded in-memory publication runs under the coordinator cancellation lock.
        // Terminal metadata is written by the existing IO summary collector. A crash before
        // that write leaves the durable intent needing review, never replay authority.
        ctx.complete(result) {
            synchronized(output) {
                output.value = (output.value + (ctx.taskId to NativeTaskOutput(result, bounded, answerHandled)))
                    .entries.toList().takeLast(128).associate { it.toPair() }
            }
        }
        com.unoone.agent.voice.VoiceLatency.recorder.mark(trace, com.unoone.agent.core.latency.LatencyStage.UI_STATE_PUBLISHED)
        return WorkerResult.Finished(result)
    }
    private fun submit(kind: WorkerKind, text: String, taskScope: TaskScope, source: TaskSource,
        generation: Long, trace: LatencyToken? = null,
        globalGeneration: Long? = null, authority: NativeCommandAuthority? = null,
        ingress: NativeCommandIngress? = null): Admission = synchronized(historyLock) {
        if (!DistributionPolicy.admits(taskScope)) return@synchronized Admission.Rejected(RejectionReason.CLOSED)
        if (journal.health != "HEALTHY") return@synchronized Admission.Rejected(RejectionReason.CLOSED)
        if ((kind == search) && (text.isBlank() || text.length > 4000))
            return@synchronized Admission.Rejected(RejectionReason.INVALID_REQUEST)
        if (!AgentRuntimeGate.isEnabled()) return@synchronized Admission.Rejected(RejectionReason.CLOSED)
        val requestId = UUID.randomUUID().toString()
        VoiceLatency.recorder.bindRequest(requestId, trace)
        VoiceLatency.recorder.mark(trace, LatencyStage.TASK_ENQUEUED)
        // Even non-suspending foreground submissions get an explicit immutable classification.
        // Install before submit(): the coordinator may start executing before it returns an ID.
        val commandAuthority = authority ?: if (kind == command || kind == voice)
            NativeCommandAuthority(background = false, owner = null) else null
        commandAuthority?.let { commandAuthorities[requestId] = it }
        ingress?.let { commandIngresses[requestId] = it }
        val admission = coordinator.submit(TaskRequest(RequestId(requestId), kind,
            text, taskScope, generation, source,
            priority = if (kind == command || kind == voice) TaskPriority.INTERACTIVE else TaskPriority.NORMAL),
            admissionValid = { DistributionPolicy.admits(taskScope) && AgentRuntimeGate.isEnabled() &&
                (globalGeneration == null || globalGeneration == GlobalTaskCancellation.generation) && commandAuthority?.isActive != false })
        if (admission is Admission.Accepted) {
            commandAuthority?.bind(admission.taskId) { cancelTask(it) }
            scope.launch {
                try { coordinator.await(admission.taskId) }
                finally { commandAuthorities.remove(requestId)?.close(); commandIngresses.remove(requestId) }
            }
        } else { commandAuthorities.remove(requestId)?.close(); commandIngresses.remove(requestId) }
        admission
    }
    fun submitCommand(text: String, inputType: InputType = InputType.TEXT): Admission {
        val ingress = NativeCommandIngress.current() ?: orchestrator.captureCommandIngress()
        val generation = coordinator.captureGeneration()
        if (orchestrator.handleImmediateInput(text, inputType)) return Admission.Rejected(RejectionReason.INVALID_REQUEST)
        val authorized = try { orchestrator.authorizeTaskScope(text) }
            catch (_: TaskScopePreparingException) { return Admission.Rejected(RejectionReason.PREPARING) }
            catch (_: IllegalArgumentException) { return Admission.Rejected(RejectionReason.INVALID_REQUEST) }
        return submit(if (inputType == InputType.VOICE) voice else command, text,
            authorized, if (inputType == InputType.VOICE) TaskSource.VOICE else TaskSource.TEXT, generation,
            globalGeneration = ingress.stopGeneration, ingress = ingress)
    }
    /** Only direct foreground text binds both Stop epochs at submit. Captures and
     * scheduled work keep their original authority across suspended preparation. */
    suspend fun submitPreparedCommand(text: String, inputType: InputType = InputType.TEXT,
        admissionGeneration: Long? = null, background: Boolean = false, callerJob: Job? = null): Admission {
        val ingress = currentCoroutineContext()[NativeCommandIngress] ?: orchestrator.captureCommandIngress()
        val authority = NativeCommandAuthority(background, callerJob ?: currentCoroutineContext()[Job])
        currentCoroutineContext().ensureActive()
        val directText = inputType == InputType.TEXT && !background
        val initialEpoch = coordinator.captureGeneration()
        val captured = ingress.stopGeneration
        if (orchestrator.handleImmediateInput(text, inputType)) return Admission.Rejected(RejectionReason.INVALID_REQUEST)
        // A caller cannot replace an older capture with a different ticket.
        if ((admissionGeneration != null && admissionGeneration != captured) ||
            (!directText && captured != GlobalTaskCancellation.generation))
            return Admission.Rejected(RejectionReason.CLOSED)
        val resolvedIngress = orchestrator.resolveCommandIngress(ingress)
        orchestrator.ensureTaskScopesReady()
        if (!authority.isActive || (!directText && GlobalTaskCancellation.generation != captured))
            return Admission.Rejected(RejectionReason.CLOSED)
        val authorized = try { orchestrator.authorizeTaskScope(text, freshlyPrepared = true) }
            catch (_: TaskScopePreparingException) { return Admission.Rejected(RejectionReason.PREPARING) }
            catch (_: IllegalArgumentException) { return Admission.Rejected(RejectionReason.INVALID_REQUEST) }
        val stop = if (directText) GlobalTaskCancellation.generation else captured
        val epoch = if (directText) coordinator.captureGeneration() else initialEpoch
        return submit(if (inputType == InputType.VOICE) voice else command, text, authorized,
            if (inputType == InputType.VOICE) TaskSource.VOICE else TaskSource.TEXT,
            epoch, currentCoroutineContext()[CurrentLatencyContext]?.token, stop, authority, resolvedIngress)
    }
    /** Called only after displaying this exact task's package/goal/limits and receiving consent. */
    fun submitOwl(consent: com.unoone.agent.owl.OwlTaskConsent, registry: com.unoone.agent.phonecontrol.AppRegistry): Admission {
        if (!DistributionPolicy.allowsDeviceAutomation()) return Admission.Rejected(RejectionReason.CLOSED)
        val generation = coordinator.captureGeneration()
        // Never replace the review's global epoch with a fresh one at Approve/IO completion.
        if (consent.approvalEpoch != GlobalTaskCancellation.generation ||
            !AgentRuntimeGate.isEnabled() || journal.health != "HEALTHY") return Admission.Rejected(RejectionReason.CLOSED)
        val parsed = com.unoone.agent.NativeDeviceCommands.parse(consent.instruction) { name ->
            (registry.resolve(name) as? com.unoone.agent.phonecontrol.AppRegistry.Resolution.Found)?.app?.packageName
        } ?: return Admission.Rejected(RejectionReason.INVALID_REQUEST)
        val goals = if (parsed is com.unoone.agent.NativeDeviceGoal.Sequence) parsed.goals else listOf(parsed)
        val supported = goals.withIndex().all { (index, goal) -> when (goal) {
            is com.unoone.agent.NativeDeviceGoal.OpenApp -> index == 0
            is com.unoone.agent.NativeDeviceGoal.ReadScreen, is com.unoone.agent.NativeDeviceGoal.Find,
            is com.unoone.agent.NativeDeviceGoal.Click, is com.unoone.agent.NativeDeviceGoal.Interact -> true
            is com.unoone.agent.NativeDeviceGoal.Current -> goal.command == "read"
            else -> false
        } }
        if (!supported || goals.size > consent.maxSteps || goals.any { it is com.unoone.agent.NativeDeviceGoal.NeedsUser } ||
            com.unoone.agent.NativeDeviceCommands.scopePackages(parsed) { consent.packageName } != setOf(consent.packageName))
            return Admission.Rejected(RejectionReason.INVALID_REQUEST)
        if (consent.approvalEpoch != GlobalTaskCancellation.generation)
            return Admission.Rejected(RejectionReason.CLOSED)
        val key = UUID.randomUUID().toString()
        owlRequests[key] = consent to goals
        val admitted = coordinator.submit(TaskRequest(RequestId(key), owl, key,
            TaskScope(setOf(TaskCapability.UI_READ, TaskCapability.UI_WRITE, TaskCapability.MODEL), setOf(consent.packageName)),
            generation, TaskSource.NATIVE, TaskPriority.INTERACTIVE,
            TaskBudget(consent.maxSeconds * 1000L, actions = 128, modelCalls = consent.maxSteps)))
        if (admitted is Admission.Rejected) owlRequests.remove(key)
        if (admitted is Admission.Accepted) {
            // await is terminal even when cancelled before the worker removes its request.
            scope.launch { try { coordinator.await(admitted.taskId) } finally { owlRequests.remove(key) } }
        }
        return admitted
    }

    /** Host-only adapter: no renderer capability grant and no model-selected tools. */
    internal fun submitReviewedNote(database: com.unoone.agent.storage.db.UnoOneDatabase,
        review: com.unoone.agent.conversation.NoteNativeReview, checkActive: () -> Unit): Admission {
        checkActive()
        if (!AgentRuntimeGate.isEnabled() || journal.health != "HEALTHY" || review.generation != GlobalTaskCancellation.generation)
            return Admission.Rejected(RejectionReason.CLOSED)
        val key = UUID.randomUUID().toString()
        noteCalls[key] = NoteCall(database,review,checkActive)
        val admission = coordinator.submit(TaskRequest(RequestId(key),noteSave,key,
            TaskScope(setOf(TaskCapability.LOCAL_WRITE)),coordinator.captureGeneration(),TaskSource.NATIVE,
            TaskPriority.INTERACTIVE,TaskBudget(wallMillis=30_000,actions=1,modelCalls=0)),
            admissionValid={ AgentRuntimeGate.isEnabled() && review.generation == GlobalTaskCancellation.generation && runCatching(checkActive).isSuccess })
        if (admission is Admission.Rejected) noteCalls.remove(key)
        if (admission is Admission.Accepted) scope.launch { try { coordinator.await(admission.taskId) } finally { noteCalls.remove(key) } }
        return admission
    }

    internal fun submitPersonal(prompt: String, checkActive: () -> Unit): Admission {
        checkActive()
        if (!AgentRuntimeGate.isEnabled() || journal.health != "HEALTHY" || prompt.toByteArray().size > 12_000)
            return Admission.Rejected(RejectionReason.CLOSED)
        val key = UUID.randomUUID().toString()
        personalCalls[key] = PersonalCall(prompt, checkActive)
        val admitted = coordinator.submit(TaskRequest(RequestId(key), personal, key,
            TaskScope(setOf(TaskCapability.MODEL)), coordinator.captureGeneration(), TaskSource.NATIVE,
            TaskPriority.INTERACTIVE, TaskBudget(wallMillis = 60_000, actions = 0, modelCalls = 1)))
        if (admitted is Admission.Rejected) personalCalls.remove(key)
        if (admitted is Admission.Accepted) scope.launch { try { coordinator.await(admitted.taskId) } finally { personalCalls.remove(key) } }
        return admitted
    }
    internal fun submitPersonalFamily(permit: com.unoone.agent.personal.PersonalDraftPermit, sourcePrompt: String, draftPrompt: String, checkActive: () -> Unit): Admission {
        checkActive()
        if (!AgentRuntimeGate.isEnabled() || journal.health != "HEALTHY") return Admission.Rejected(RejectionReason.CLOSED)
        return personalFamily.submit(coordinator, permit, sourcePrompt, draftPrompt, checkActive)
    }
    internal fun personalFamilyOutput(id: TaskId): String = personalFamily.output(id)
    internal fun discardPersonalOutput(id: TaskId) { personalFamily.discard(id); synchronized(output) { output.value = output.value - id } }
    fun submitNotesSearch(query: String): Admission = submit(search, query,
        TaskScope(setOf(TaskCapability.LOCAL_READ)), TaskSource.NATIVE, coordinator.captureGeneration())
    fun submitDraft(prompt: String, requiredPhrases: List<String> = emptyList()): Admission {
        val encoded = try { DraftRequest(prompt, requiredPhrases).encode() }
            catch (_: IllegalArgumentException) { return Admission.Rejected(RejectionReason.INVALID_REQUEST) }
        return submit(draft, encoded, TaskScope(setOf(TaskCapability.MODEL)), TaskSource.NATIVE, coordinator.captureGeneration())
    }
    /** A supervised parent with two least-privilege children; outputs remain child-scoped. */
    fun submitPreparation(query: String, draftRequest: String, requiredPhrases: List<String> = emptyList()): Admission {
        if (query.isBlank() || draftRequest.isBlank() || query.length > 4000 || draftRequest.length > 4000)
            return Admission.Rejected(RejectionReason.INVALID_REQUEST)
        val encoded = try { DraftRequest(draftRequest, requiredPhrases).encode() }
            catch (_: IllegalArgumentException) { return Admission.Rejected(RejectionReason.INVALID_REQUEST) }
        val instruction = org.json.JSONObject().put("query", query).put("draft", encoded).toString()
        return submit(preparation, instruction, TaskScope(setOf(TaskCapability.LOCAL_READ, TaskCapability.MODEL)),
            TaskSource.NATIVE, coordinator.captureGeneration())
    }
    /** Does not cancel, undo, resume, or authorize any task. Must be explicitly requested.
     *  Suspend (not runBlocking): the UI invites this from the main thread; a blocking clear
     *  would stall composition while tasks drain. */
    suspend fun clearMetadataHistory(): Boolean {
        val globalGeneration = GlobalTaskCancellation.generation
        val reservation = coordinator.beginMaintenance() ?: return false
        val maintenanceTaskId = TaskId(UUID.randomUUID().toString())
        fun checkMaintenance() {
            if (GlobalTaskCancellation.generation != globalGeneration)
                throw CancellationException("Maintenance stopped")
            reservation.checkActive()
        }
        try {
            // Fail fast for existing independent browser/skill owners. A racing acquisition
            // is handled by cancellable lease waits, never by owner snapshots alone.
            if (ProcessTaskResources.ui.owner() != null || ProcessTaskResources.model.owner() != null ||
                ExclusiveBrainLeaseState.isActive()) return false
            return coroutineScope {
                val waitingJob = currentCoroutineContext()[Job]!!
                val revocation = launch(Dispatchers.Default) {
                    while (isActive) {
                        try { checkMaintenance() }
                        catch (e: CancellationException) { waitingJob.cancel(e); return@launch }
                        delay(10)
                    }
                }
                try {
                    ProcessTaskResources.ui.withLease(maintenanceTaskId, ::checkMaintenance) {
                        ProcessTaskResources.model.withLease(maintenanceTaskId, ::checkMaintenance) {
                            synchronized(historyLock) {
                                checkMaintenance()
                                val cleared = journal.clearMetadataHistory {
                                    checkMaintenance()
                                    ProcessTaskResources.ui.owner() == maintenanceTaskId &&
                                        ProcessTaskResources.model.owner() == maintenanceTaskId &&
                                        !ExclusiveBrainLeaseState.isActive()
                                }
                                if (cleared) {
                                    clearedTaskIds.retainAll(tasks.value.map { it.id }.toSet())
                                    clearedTaskIds.addAll(tasks.value.map { it.id })
                                    output.value = emptyMap()
                                }
                                cleared
                            }
                        }
                    }
                } finally { revocation.cancel() }
            }
        } catch (_: CancellationException) {
            return false
        } finally {
            reservation.close()
        }
    }
    suspend fun await(id: TaskId): TaskResult = coordinator.await(id)
    fun cancelTask(id: TaskId): CancelReceipt {
        val receipt = coordinator.cancel(id)
        receipt.cancelled.forEach(orchestrator::cancelTaskOwner)
        return receipt
    }
}

/** UTF-8 byte budget is checked before append; never join an unbounded intermediate. */
internal fun boundedTaskText(parts: Sequence<String>, maxBytes: Int = 32768): String {
    require(maxBytes >= 0)
    val out = StringBuilder(minOf(maxBytes, 4096))
    var bytes = 0
    for (part in parts) {
        var i = 0
        while (i < part.length) {
            val cp = Character.codePointAt(part, i)
            val cost = when { cp <= 0x7f -> 1; cp <= 0x7ff -> 2; cp <= 0xffff -> 3; else -> 4 }
            if (bytes + cost > maxBytes) return out.toString()
            out.appendCodePoint(cp)
            bytes += cost
            i += Character.charCount(cp)
        }
    }
    return out.toString()
}

internal class TaskModelBusy : IllegalStateException("MODEL_BUSY")
internal fun draftErrorResult(error: Result.Error): TaskResult = TaskResult(
    if (error.cause is TaskModelBusy) TaskOutcome.NEEDS_USER else TaskOutcome.UNVERIFIED)
