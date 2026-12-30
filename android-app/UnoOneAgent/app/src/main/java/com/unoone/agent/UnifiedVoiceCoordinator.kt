package com.unoone.agent

import android.content.Context
import android.os.SystemClock
import com.unoone.agent.core.voice.*
import com.unoone.agent.core.latency.*
import com.unoone.agent.core.runtime.*
import com.unoone.agent.core.task.*
import com.unoone.agent.voice.VoiceLatency
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** Intake and review only. Every action uses the existing NativeTaskRuntime coordinator. */
class UnifiedVoiceCoordinator(private val context: Context, private val orchestrator: AgentOrchestrator,
    private val appResolver: VoiceAppResolver = VoiceAppResolver { name ->
        when (val found = com.unoone.agent.phonecontrol.AppRegistry(context).resolve(name)) {
            is com.unoone.agent.phonecontrol.AppRegistry.Resolution.Found -> AppResolution.Resolved(AppChoice(found.app.packageName, name))
            // 2026-11-29: two apps sharing one exact name (two "Calendar"s) used to end here as
            // "unavailable". Still exact names only: steps that tap or type inside an app never guess.
            else -> com.unoone.agent.phonecontrol.AppFinder(context).findExact(name)
                ?.let { AppResolution.Resolved(AppChoice(it.packageName, it.label)) } ?: AppResolution.Unavailable
        }
    },
    /** The app a plainly spoken "open X" means: the name as people say it ("what's app", "the camera", "google maps"). */
    private val spokenApp: (String) -> AppChoice? = { name ->
        (appResolver.resolve(name) as? AppResolution.Resolved)?.app
            // A loosely matched name never lands on a bank, wallet or payment app ("open bank", "open pay",
            // "show me the money"): those are only ever named exactly, and then refused further on.
            ?: com.unoone.agent.phonecontrol.AppFinder(context).find(name)
                ?.takeUnless { com.unoone.agent.safety.FinanceApps.isFinancial(it.packageName, it.label) || Regex("\\bpay\\b|pay$", RegexOption.IGNORE_CASE).containsMatchIn(it.label) }
                ?.let { AppChoice(it.packageName, it.label) }
    }
) {
    private val gate = VoiceReviewGate()
    private val reviewState = MutableStateFlow<VoiceTaskReview?>(null)
    val review = reviewState.asStateFlow()
    private val statusState = MutableStateFlow("")
    val status = statusState.asStateFlow()
    private val stopRegistration = GlobalTaskCancellation.register(this) { it.clear() }
    private val reviewLock = Any()
    private val reviewTraces = mutableMapOf<String, LatencyToken?>()
    private val reviewScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    fun clear() = clearWithOutcome(LatencyOutcome.CANCELLED)
    private fun clearWithOutcome(outcome: LatencyOutcome) = synchronized(reviewLock) {
        reviewTraces.values.forEach { VoiceLatency.recorder.close(it, outcome) }
        reviewTraces.clear(); gate.clear(); reviewState.value = null
    }
    fun ownsTrace(trace: LatencyToken?): Boolean = synchronized(reviewLock) {
        trace != null && reviewTraces.values.any { it == trace }
    }
    private fun environment() = VoiceRouteEnvironment(AgentRuntimeGate.isEnabled(), GlobalTaskCancellation.generation, SystemClock.elapsedRealtime())

    fun capture(): VoiceIngress {
        val generation = GlobalTaskCancellation.generation
        val source = com.unoone.agent.overlay.ForegroundWindowEvidence.capture()
        val evidence = source?.takeIf { it.isFresh(SystemClock.elapsedRealtime(), generation) }
            ?.let { UnderlyingAppEvidence(it.packageName, it.windowId, it.capturedAtElapsedMs) }
        val ingress = VoiceIngress(UUID.randomUUID().toString(), "", generation, SystemClock.elapsedRealtime(), evidence,
            gate.pendingReview()?.reviewId ?: orchestrator.pendingVoiceReviewId())
        val trace = VoiceLatency.recorder.begin(LatencyOrigin.FOREGROUND)
        VoiceLatency.recorder.bindRequest(ingress.requestId, trace)
        VoiceLatency.recorder.mark(trace, LatencyStage.MIC_REQUEST)
        return ingress
    }

    suspend fun accept(ingress: VoiceIngress, trace: LatencyToken? = VoiceLatency.recorder.forRequest(ingress.requestId)) {
        val callerJob = currentCoroutineContext()[Job]
        // Continuity (2026-11-16): the spoken turn joins the conversation the owner is in —
        // the thread on screen, else the latest live thread — exactly the thread the run itself
        // will adopt. It used to open a brand-new thread named after this request id; being the
        // newest thread, that one-line thread was then adopted by the run too, so every voice
        // command started a fresh conversation and the ongoing one was abandoned.
        val thread = orchestrator.resolveOngoingThreadId()
        withContext(CurrentLatencyContext(trace) + ConversationSession(ingress.requestId, "voice", thread)) {
            VoiceLatency.recorder.acceptOwnership(trace)
            try { acceptOwned(ingress, trace, callerJob) }
            catch (cancel: CancellationException) { VoiceLatency.recorder.close(trace, LatencyOutcome.CANCELLED); throw cancel }
            catch (error: Exception) { VoiceLatency.recorder.close(trace, LatencyOutcome.FAILED); throw error }
            finally { if (!ownsTrace(trace)) VoiceLatency.recorder.close(trace, LatencyOutcome.COMPLETED_NON_ACTION) }
        }
    }
    private suspend fun acceptOwned(heard: VoiceIngress, trace: LatencyToken?, callerJob: Job?) {
        // 2026-11-29: tidy what was heard (the recogniser's full stop, "please", "can you", the
        // wake word) before any rule reads it, and turn "start / go to / show me <an installed
        // app>" into the one open sentence the grammar knows. Same gates afterwards.
        // Left exactly as heard: the careful "use owl …" / "device: …" forms and a yes/no to a waiting review.
        val exact = heard.transcript.trim().let { it.startsWith("use owl", true) || it.startsWith("device:", true) || it.equals("yes", true) } ||
            VoiceReviewGate.speechDecision(heard.transcript) != null
        // What is passed on keeps every word the owner said; only the wake word and the closing full stop go.
        val light = if (exact) heard.transcript else com.unoone.agent.core.voice.SpokenCommand.light(heard.transcript)
        // For matching only: without "please / can you / for me".
        val tidy = if (exact) heard.transcript else com.unoone.agent.core.voice.SpokenCommand.clean(heard.transcript)
        val deviceWords = tidy.takeIf { !exact && it in setOf("go home", "go back", "read screen", "open camera") }
        val asksOpen = if (exact || deviceWords != null) null else com.unoone.agent.core.voice.SpokenCommand.openAsk(tidy)
        val quickAsk = !exact && orchestrator.ownsQuick(tidy)
        val ownedByLane = !exact && (quickAsk || (asksOpen?.sure != true && orchestrator.ownsSpoken(light)))
        // A question wins over a loose "show me …": "show me the weather" is a weather ask, not the Weather app.
        val opened = asksOpen?.takeIf { !ownedByLane }?.let { ask -> spokenApp(ask.name) }
        val ingress = heard.copy(transcript = deviceWords ?: if (quickAsk) tidy else light)
        // Stop is intentionally ahead of every stale check, including approval resolution.
        if (com.unoone.agent.voice.VoiceControlPolicy.isStop(ingress.transcript)) {
            clear(); orchestrator.cancelCurrentCommand(); return
        }
        if (!AgentRuntimeGate.isEnabled() || ingress.captureGlobalGeneration != GlobalTaskCancellation.generation) { VoiceLatency.recorder.close(trace, LatencyOutcome.REJECTED); return }
        orchestrator.recordTurn("user", com.unoone.agent.core.util.InputSanitizer.sanitize(light))
        if (orchestrator.resolvePendingVoiceConfirmation(ingress)) return
        if (VoiceReviewGate.speechDecision(ingress.transcript) == null && !ingress.transcript.trim().equals("yes", true))
            orchestrator.invalidateLegacyVoiceReview()
        if (RetainedVoiceRules.requiresDraftClarification(ingress.transcript)) {
            clear(); say("I can prepare a draft, not send it. Say draft WhatsApp or draft email with the exact recipient and message; review and send yourself."); return
        }
        // Fixed lanes (reminders, notes, your day, memory, weather, calendar, phone actions, web
        // lookups) take the same path as typing. They used to fall to the bare model or the
        // device grammar. The rules that were already fixed for voice keep their place.
        if (!ingress.transcript.trim().startsWith("use owl", true) && (orchestrator.isDeterministicVoiceRule(ingress.transcript) || ownedByLane)) {
            clear(); await(orchestrator.taskRuntime.submitPreparedCommand(ingress.transcript, com.unoone.agent.core.model.InputType.VOICE, ingress.captureGlobalGeneration, callerJob = callerJob), trace); return
        }
        // The app is named to the grammar by the name under its icon, in quotes, so the grammar's
        // own checks (payments, passwords, final sends) still read it and still refuse.
        // 2026-12-19 cure: the grammar receives the TIDIED sentence (recogniser period, politeness
        // and wake word removed, quoted values preserved) — exactly as SpokenCommandTest encodes.
        val route = VoiceRouteCompiler.route(
            (if (opened != null) ingress.copy(transcript = "open \"${opened.label.replace("\"", "")}\"") else ingress)
                .let { i -> i.copy(transcript = com.unoone.agent.core.voice.SpokenCommand.clean(i.transcript)) },
            environment(), appResolver, gate)
        VoiceLatency.recorder.bindRequest(ingress.requestId, trace)
        when (route) {
            VoiceRoute.Stop -> orchestrator.cancelCurrentCommand()
            is VoiceRoute.ConfirmationReply -> completeReview(route, trace, callerJob)
            is VoiceRoute.Native -> {
                clear(); VoiceLatency.recorder.route(trace, LatencyPath.NATIVE)
                await(orchestrator.taskRuntime.submitVoicePurpose(route.purpose, trace, callerJob), trace)
            }
            is VoiceRoute.NeedsOwlReview -> {
                clear()
                if (!VoicePurposeAdapter.owlSupported(route.purpose)) { VoiceLatency.recorder.close(trace, LatencyOutcome.NEEDS_USER); say("This exact scope is not supported by Owl. No action was executed."); return }
                if (!com.unoone.agent.phonecontrol.ScreenshotCapture.hasPermission()) {
                    say("Grant screen capture permission in UnoOne, then make a new request. Nothing will run automatically."); VoiceLatency.recorder.close(trace, LatencyOutcome.NEEDS_USER); return
                }
                val now = SystemClock.elapsedRealtime()
                // Review expires in 60 seconds; approved execution has a separately disclosed
                // 180-second ceiling. The former 60-second execution default was below the
                // measured ~72–74s full-prompt host call and would truncate valid Owl work.
                val review = VoiceTaskReview(UUID.randomUUID().toString(), route.purpose, now, now + 60000,
                    maxSteps = route.purpose.steps.size, maxSeconds = 180)
                synchronized(reviewLock) {
                    gate.publish(review); reviewState.value = review; reviewTraces[review.reviewId] = trace
                }
                reviewScope.launch {
                    delay(60000)
                    synchronized(reviewLock) {
                        if (reviewState.value?.reviewId == review.reviewId) clearWithOutcome(LatencyOutcome.TIMED_OUT)
                    }
                }
                VoiceLatency.recorder.mark(trace, LatencyStage.APPROVAL_SHOWN)
                say(VoicePurposeAdapter.description(review))
                gate.markQuestionReady(review.reviewId, SystemClock.elapsedRealtime())
                VoiceLatency.recorder.mark(trace, LatencyStage.APPROVAL_READY)
            }
            // 2026-12-19 owner unification: ONE harness. Speech enters the same command pipeline
            // typing uses; the pipeline's own classifier and gates decide the lanes and safety.
            VoiceRoute.Standard -> {
                clear(); await(orchestrator.taskRuntime.submitPreparedCommand(ingress.transcript, com.unoone.agent.core.model.InputType.VOICE, ingress.captureGlobalGeneration, callerJob = callerJob), trace)
            }
            is VoiceRoute.Clarify -> {
                if (VoiceReviewGate.speechDecision(ingress.transcript) != null || ingress.transcript.trim().equals("yes", true)) {
                    statusState.value = route.reason; VoiceLatency.recorder.close(trace, LatencyOutcome.REJECTED); return
                }
                clear()
                say(com.unoone.agent.core.voice.SpokenCommand.plain(route.reason))
            }
            is VoiceRoute.Blocked -> { clear(); say(com.unoone.agent.core.voice.SpokenCommand.plain(route.reason)); VoiceLatency.recorder.close(trace, LatencyOutcome.REJECTED) }
        }
    }
    suspend fun button(displayed: VoiceTaskReview, decision: ReviewDecision) {
        val callerJob = currentCoroutineContext()[Job]
        val reply = gate.consumeButton(displayed.reviewId, displayed.purpose.requestId,
            displayed.purpose.captureGlobalGeneration, decision, environment()) ?: return
        completeReview(reply, null, callerJob)
    }
    private suspend fun completeReview(reply: VoiceRoute.ConfirmationReply, trace: LatencyToken?, callerJob: Job?) {
        val owned = synchronized(reviewLock) {
            val displayed = reviewState.value ?: return
            if (displayed.reviewId != reply.reviewId || displayed.purpose.requestId != reply.requestId) return
            reviewState.value = null
            displayed to reviewTraces.remove(displayed.reviewId)
        }
        // A spoken approval is its own non-action capture, never the task's identity.
        if (trace != owned.second) VoiceLatency.recorder.close(trace, LatencyOutcome.COMPLETED_NON_ACTION)
        withContext(CurrentLatencyContext(owned.second) + ConversationSession(owned.first.purpose.requestId, "voice")) {
            VoiceLatency.recorder.mark(owned.second, LatencyStage.APPROVAL_RESPONSE)
            VoiceLatency.recorder.mark(owned.second, LatencyStage.APPROVAL_RESOLVED)
            try {
                if (reply.decision != ReviewDecision.CONFIRM) {
                    say("Cancelled."); VoiceLatency.recorder.close(owned.second, LatencyOutcome.CANCELLED)
                } else await(orchestrator.taskRuntime.submitVoiceOwl(owned.first, owned.second, callerJob), owned.second)
            } finally { VoiceLatency.recorder.close(owned.second, LatencyOutcome.INTERRUPTED) }
        }
    }
    private suspend fun await(admission: Admission, trace: LatencyToken?) {
        if (admission is Admission.Rejected) { statusState.value = "Not admitted: ${admission.reason}"; VoiceLatency.recorder.close(trace, LatencyOutcome.REJECTED); return }
        admission as Admission.Accepted
        VoiceLatency.recorder.bindRequest(admission.taskId.value, trace)
        statusState.value = "Queued — not completed"
        val generation = GlobalTaskCancellation.generation
        try {
            val result = orchestrator.taskRuntime.await(admission.taskId)
            val output = orchestrator.taskRuntime.results.value[admission.taskId]
            val status = output?.text?.takeIf { it.isNotBlank() } ?: result.outcome.name
            statusState.value = status
            // A short spoken summary owns the answer even if its full written receipt differs.
            if (AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation &&
                output?.answerHandled != true && result.outcome != TaskOutcome.CANCELLED)
                orchestrator.speakVoiceStatus(status)
            VoiceLatency.recorder.close(trace, if (result.reason == TaskReason.BUDGET_EXHAUSTED) LatencyOutcome.TIMED_OUT else when(result.outcome) {
                TaskOutcome.VERIFIED -> LatencyOutcome.VERIFIED
                TaskOutcome.ACTION_VERIFIED -> LatencyOutcome.ACTION_VERIFIED
                TaskOutcome.RESPONDED -> LatencyOutcome.COMPLETED_NON_ACTION
                TaskOutcome.NEEDS_USER -> LatencyOutcome.NEEDS_USER
                TaskOutcome.FAILED -> LatencyOutcome.FAILED
                TaskOutcome.CANCELLED -> LatencyOutcome.CANCELLED
                TaskOutcome.UNVERIFIED -> LatencyOutcome.UNVERIFIED
            })
        } catch (cancel: CancellationException) {
            // Defence in depth for the waiter; runtime ownership already revokes before this
            // catch can run, including cancellation between acceptance and ID binding.
            orchestrator.taskRuntime.cancelTask(admission.taskId)
            throw cancel
        } finally { VoiceLatency.recorder.close(trace, LatencyOutcome.INTERRUPTED) }
    }
    private suspend fun say(text: String) { statusState.value = text; orchestrator.speakVoiceStatus(text) }
}
