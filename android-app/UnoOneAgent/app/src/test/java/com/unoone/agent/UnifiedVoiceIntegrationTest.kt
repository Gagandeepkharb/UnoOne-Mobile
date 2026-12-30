package com.unoone.agent

import android.app.Application
import android.os.SystemClock
import androidx.room.Room
import com.unoone.agent.core.device.*
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.runtime.*
import com.unoone.agent.core.task.*
import com.unoone.agent.core.voice.*
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.task.NativeTaskFixture
import com.unoone.agent.voice.VoiceModule
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.mockito.kotlin.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real intake -> runtime admission -> native session; dependencies never manufacture authority. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UnifiedVoiceIntegrationTest {
    private val automationBuild = com.unoone.agent.distribution.DistributionBuild.DEVELOPMENT
    private fun requireAutomationQueue() = org.junit.Assume.assumeTrue(
        "Requires admission of a native or Owl route", automationBuild)

    private fun assertRestrictedRejection() {
        assertTrue(adapter.actions.isEmpty())
        assertTrue(orchestrator.taskRuntime.tasks.value.isEmpty())
        assertTrue(orchestrator.taskRuntime.results.value.isEmpty())
        assertNull(intake.review.value)
        assertEquals("Not admitted: CLOSED", intake.status.value)
    }

    private lateinit var fixture: NativeTaskFixture
    private lateinit var db: UnoOneDatabase
    private lateinit var orchestrator: AgentOrchestrator
    private lateinit var intake: UnifiedVoiceCoordinator
    private val gmail = "com.google.android.gm"
    private val adapter = RecordingAdapter()
    private var originalApplicationFlags = 0

    private class RecordingAdapter : DeviceAdapter {
        var pkg = "com.unoone.agent"
        var sequence = 0L
        var reject = false
        var observationBarrier: Pair<CompletableDeferred<Unit>, CompletableDeferred<Unit>>? = null
        val actions = java.util.concurrent.CopyOnWriteArrayList<DeviceAction>()
        override fun withObservationPackages(packages: Set<String>): DeviceAdapter = this
        override suspend fun observe(): PerceptionState {
            observationBarrier?.let { barrier ->
                observationBarrier = null
                barrier.first.complete(Unit)
                barrier.second.await()
            }
            val bounds = RectData(0, 0, 100, 100)
            return PerceptionState(UiSnapshot("s${sequence++}", SystemClock.elapsedRealtime(), actions.size.toLong(), bounds,
                listOf(UiWindow(1, pkg, bounds, emptyList()))))
        }
        override suspend fun execute(action: DeviceAction, state: PerceptionState, guard: DeviceExecutionGuard): DeviceDispatch {
            guard.validate(action, state, SystemClock.elapsedRealtime())
            actions += action
            if (!reject && action is DeviceAction.OpenApp) pkg = action.packageName
            return DeviceDispatch(!reject)
        }
        override suspend fun awaitSettled(afterEventSequence: Long, timeoutMs: Long) {}
    }

    @Before fun setup() = runBlocking {
        // Main actions must not be queued behind the test's runBlocking on the Robolectric thread.
        Dispatchers.setMain(Dispatchers.Unconfined)
        AgentRuntimeGate.setEnabled(true)
        fixture = NativeTaskFixture()
        // Positive native integration tests intentionally exercise a development host APK.
        originalApplicationFlags = fixture.context.applicationInfo.flags
        fixture.context.applicationInfo.flags = originalApplicationFlags or android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE
        db = Room.inMemoryDatabaseBuilder(fixture.context, UnoOneDatabase::class.java).allowMainThreadQueries().build()
        orchestrator = AgentOrchestrator(fixture.context, db.noteDao(), db.actionLogDao(), db.memoryDao(), db.skillDao(),
            conversationDao = db.conversationTurnDao(),
            deviceBrainProvider = { error("Native route called model controller") },
            deviceBrainFactory = { error("Native route constructed model controller") },
            deviceAdapterProvider = { adapter })
        val voice = mock<VoiceModule>()
        whenever(voice.currentLanguage()).thenReturn("en")
        // Explicit language and trace avoid executing currentLanguage() with a pending matcher.
        whenever(voice.speakAwait(any(), any(), anyOrNull())).thenReturn(Result.Success(Unit))
        orchestrator.setVoiceModule(voice)
        orchestrator.ensureTaskScopesReady()
        intake = UnifiedVoiceCoordinator(fixture.context, orchestrator, VoiceAppResolver { name ->
            AppResolution.Resolved(if (name.equals("Calculator", true)) AppChoice("com.android.calculator2", "Calculator")
                else AppChoice(gmail, "Gmail"))
        })
    }
    @After fun cleanup() {
        intake.clear()
        orchestrator.taskRuntime.coordinator.close()
        fixture.context.applicationInfo.flags = originalApplicationFlags
        com.unoone.agent.phonecontrol.ScreenshotCapture.clearProjection()
        fixture.close()
        db.close()
        Dispatchers.resetMain()
    }
    private fun ingress(text: String) = VoiceIngress(java.util.UUID.randomUUID().toString(), text,
        GlobalTaskCancellation.generation, SystemClock.elapsedRealtime(), null, null)

    @Test fun spokenMailAndPartialResultsPersistOnlyReceipts() = runBlocking {
        for (ok in listOf(true,false)) {
            val marker = "SyntheticMailBody" + ok
            orchestrator.quickAnswerProvider = { com.unoone.agent.life.QuickAnswers.Answer(marker,marker,"mail_detail",ok) }
            withTimeout(10000) { intake.accept(ingress("read my latest email")) }
            val turns = db.conversationTurnDao().getAll().first()
            assertTrue(turns.any { it.role=="assistant" && it.content.contains(if(ok) "Mail retrieved" else "Mail check incomplete") })
            assertFalse(turns.any { marker in it.content })
            assertFalse(orchestrator.taskRuntime.results.value.values.any { marker in it.text })
        }
    }
    @Test fun dailyBriefSpeaksOnceAndStoresOnlyOneFullReplyPerRequest() = runBlocking {
        val voice = mock<VoiceModule>()
        whenever(voice.currentLanguage()).thenReturn("en")
        whenever(voice.speakAwait(any(), any(), anyOrNull())).thenReturn(Result.Success(Unit))
        orchestrator.setVoiceModule(voice)
        orchestrator.myDayProvider = { com.unoone.agent.life.DayBrief.Brief(it, "Full schedule with sources.", "One appointment.", 1) }
        orchestrator.activeThreadIdProvider = { "daily" }
        repeat(2) { withTimeout(10000) { intake.accept(ingress("what is on today")) } }
        val rows = db.conversationTurnDao().getAll().first().filter { it.role == "assistant" }
        assertEquals(listOf("Full schedule with sources.", "Full schedule with sources."), rows.map { it.content })
        verify(voice, times(2)).speakAwait(eq("One appointment."), any(), anyOrNull())
        verify(voice, never()).speakAwait(eq("Full schedule with sources."), any(), anyOrNull())
        Unit
    }

    @Test fun staleCaptureCannotDispatchOrPersist() = runBlocking {
        val stale = ingress("open Gmail").copy(captureGlobalGeneration = GlobalTaskCancellation.generation - 1)
        intake.accept(stale)
        intake.accept(stale.copy(requestId = java.util.UUID.randomUUID().toString(), transcript = "create note stale"))
        assertTrue(adapter.actions.isEmpty())
        assertTrue(orchestrator.taskRuntime.tasks.value.isEmpty())
        assertTrue(db.noteDao().recent(100).isEmpty())
        assertNull(intake.review.value)
    }

    @Test fun nativeOpenCompletesWhileModelLeaseIsUnavailable() = runBlocking {
        ProcessTaskResources.model.withLease(TaskId("model-held-by-other-task"), {}) {
            withTimeout(10_000) { intake.accept(ingress("open Gmail")) }
            if (!automationBuild) return@withLease assertRestrictedRejection()
            assertEquals(listOf(DeviceAction.OpenApp(gmail)), adapter.actions.toList())
            assertEquals(TaskOutcome.VERIFIED, orchestrator.taskRuntime.results.value.values.single().result.outcome)
            assertEquals(TaskId("model-held-by-other-task"), ProcessTaskResources.model.owner())
        }
    }

    /** 2026-11-29 phone run: each of these was refused before ("no bounded native grammar" / "unavailable or unresolved"). */
    private fun opensGmail(heard: String) = runBlocking {
        ProcessTaskResources.model.withLease(TaskId("model-held-by-other-task"), {}) {
            withTimeout(10_000) { intake.accept(ingress(heard)) }
            if (!automationBuild) return@withLease assertRestrictedRejection()
            assertEquals(heard, listOf(DeviceAction.OpenApp(gmail)), adapter.actions.toList())
            assertEquals(heard, TaskOutcome.VERIFIED, orchestrator.taskRuntime.results.value.values.single().result.outcome)
        }
    }
    @Test fun spokenOpenWithFullStopOpensTheApp() = opensGmail("Open Gmail.")
    @Test fun spokenOpenWithPleaseOpensTheApp() = opensGmail("Please open Gmail.")
    @Test fun spokenOpenAsAQuestionOpensTheApp() = opensGmail("Can you open Gmail?")
    @Test fun spokenOpenWithTheAndAppOpensTheApp() = opensGmail("Open the Gmail app")
    @Test fun spokenStartOpensTheApp() = opensGmail("Start Gmail.")
    @Test fun spokenOpenAfterTheWakeWordOpensTheApp() = opensGmail("Hey UnoOne, open Gmail")

    /** A spoken sentence owned by a fixed lane takes the typed path and is answered by that lane, with no model. */
    @Test fun spokenLaneSentenceReachesItsLaneWithoutTheModel() = runBlocking {
        val asked = mutableListOf<String>()
        orchestrator.quickAnswerProvider = { said ->
            if (com.unoone.agent.life.WeatherAsk.parse(said) == null) null
            else { asked += said; com.unoone.agent.life.QuickAnswers.Answer("Pune now: 30°.", "Pune now: 30°.", "weather", true) }
        }
        ProcessTaskResources.model.withLease(TaskId("model-held-by-other-task"), {}) {
            withTimeout(10_000) { intake.accept(ingress("What's the weather?")) }
            withTimeout(10_000) { intake.accept(ingress("Show me the weather.")) }
        }
        assertEquals(2, asked.size)
        assertTrue(adapter.actions.isEmpty())
        assertNull(intake.review.value)
    }

    /** The careful forms are left exactly as heard: tidying must not touch them. */
    @Test fun owlAndReviewRepliesAreNotTidiedOrSentToALane() = runBlocking {
        var laneCalls = 0
        orchestrator.quickAnswerProvider = { laneCalls++; null }
        withTimeout(10_000) { intake.accept(ingress("use owl to open Gmail")) }
        intake.accept(ingress("confirm"))
        intake.accept(ingress("yes"))
        assertEquals(0, laneCalls)
        assertTrue(adapter.actions.isEmpty())
        assertTrue(orchestrator.taskRuntime.tasks.value.isEmpty())
    }

    @Test fun nativeGreetingRespondsWithoutModelLeaseOrAction() = runBlocking {
        ProcessTaskResources.model.withLease(TaskId("model-held-by-other-task"), {}) {
            withTimeout(10_000) { intake.accept(ingress("hello")) }
            assertTrue(adapter.actions.isEmpty())
            assertEquals(TaskOutcome.RESPONDED, orchestrator.taskRuntime.results.value.values.single().result.outcome)
            assertEquals(TaskId("model-held-by-other-task"), ProcessTaskResources.model.owner())
        }
    }

    @Test fun directNotePersistsWhileModelLeaseIsUnavailable() = runBlocking {
        ProcessTaskResources.model.withLease(TaskId("model-held-by-other-task"), {}) {
            withTimeout(10_000) { intake.accept(ingress("create note voice integration")) }
            assertEquals(1, db.noteDao().recent(100).size)
            assertTrue(adapter.actions.isEmpty())
            assertEquals(TaskId("model-held-by-other-task"), ProcessTaskResources.model.owner())
        }
    }

    @Test fun homeWithoutAccessibilityRetainsUserControlAndNeverClaimsVerified() = runBlocking {
        withTimeout(10_000) { intake.accept(ingress("go home")) }
        assertTrue(orchestrator.isDeterministicVoiceRule("go home"))
        if (!automationBuild) return@runBlocking assertRestrictedRejection()
        assertEquals(TaskOutcome.NEEDS_USER, orchestrator.taskRuntime.results.value.values.single().result.outcome)
        assertNull(intake.review.value)
        assertTrue(adapter.actions.isEmpty())
        assertFalse(intake.status.value.equals("Done", true))
        assertFalse(orchestrator.taskRuntime.results.value.values.any { it.result.outcome == TaskOutcome.VERIFIED })
    }

    @Test fun globalNavigationRetainsExactNativeGrantsWithoutModelOrOwl() = runBlocking {
        ProcessTaskResources.model.withLease(TaskId("model-held-by-other-task"), {}) {
            listOf("go home", "open recents", "open notifications").forEach { text ->
                val call = com.unoone.agent.localbrain.RuleBasedParser.parse(text)!!
                assertTrue(orchestrator.isDeterministicVoiceRule(text))
                val scope = orchestrator.authorizeTaskScope(text)
                assertTrue(scope.objectHandles.contains(com.unoone.agent.task.TaskToolAuthorization.handle(call)))
                assertTrue(scope.packages.isEmpty())
                assertFalse(scope.capabilities.contains(TaskCapability.MODEL))
                withTimeout(10_000) { intake.accept(ingress(text)) }
                if (!automationBuild) assertRestrictedRejection()
                assertNull(intake.review.value)
            }
            assertEquals(if (automationBuild) 3 else 0, orchestrator.taskRuntime.results.value.size)
            assertTrue(orchestrator.taskRuntime.results.value.values.all { it.result.outcome == TaskOutcome.NEEDS_USER })
            assertTrue(adapter.actions.isEmpty())
            assertEquals(TaskId("model-held-by-other-task"), ProcessTaskResources.model.owner())
        }
        // Robolectric has no live accessibility service: this proves admission + fail-closed access,
        // not actual Home/Recents/Notifications dispatch or a hardware foreground predicate.
    }

    @Test fun busyUiWorkerQueuesFrozenRequestInsteadOfDroppingIt() = runBlocking {
        requireAutomationQueue()
        val held = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) {
            ProcessTaskResources.ui.withLease(TaskId("busy-ui"), {}) { held.complete(Unit); release.await() }
        }
        held.await()
        val request = ingress("open Gmail")
        val queued = async { intake.accept(request) }
        try {
            withTimeout(10_000) {
                while (orchestrator.taskRuntime.tasks.value.isEmpty()) yield()
            }
            assertTrue(adapter.actions.isEmpty())
            assertFalse(queued.isCompleted)
        } finally { release.complete(Unit) }
        withTimeout(10_000) { holder.join(); queued.await() }
        assertEquals(listOf(DeviceAction.OpenApp(gmail)), adapter.actions.toList())
    }

    @Test fun nativeFailureDoesNotReplayThroughOwl() = runBlocking {
        adapter.reject = true
        withTimeout(10_000) { intake.accept(ingress("open Gmail")) }
        if (!automationBuild) return@runBlocking assertRestrictedRejection()
        assertNull(intake.review.value)
        assertNotEquals(TaskOutcome.VERIFIED, orchestrator.taskRuntime.results.value.values.single().result.outcome)
        assertFalse(intake.status.value.equals("Done", true))
    }

    @Test fun missingCapturePermissionDoesNotRetainReplayableReview() = runBlocking {
        withTimeout(10_000) { intake.accept(ingress("use owl to open Gmail")) }
        assertNull(intake.review.value)
        intake.accept(ingress("confirm"))
        assertTrue(adapter.actions.isEmpty())
        assertTrue(orchestrator.taskRuntime.tasks.value.isEmpty())
    }

    /** Hold the actual runtime's interactive lane, rather than just a reconstructed coordinator. */
    private suspend fun withOccupiedRuntime(block: suspend CoroutineScope.() -> Unit) = coroutineScope {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        // A restricted host can still occupy the same lane with a local answer.
        // Never enable a forbidden app launch just to exercise queue ownership.
        if (automationBuild) adapter.observationBarrier = entered to release
        else orchestrator.quickAnswerProvider = { request ->
            if (com.unoone.agent.life.WeatherAsk.parse(request) == null) null else {
                entered.complete(Unit)
                release.await()
                com.unoone.agent.life.QuickAnswers.Answer("Test weather", "Test weather", "weather", true)
            }
        }
        val holder = async { intake.accept(ingress(if (automationBuild) "open Gmail" else "What's the weather?")) }
        try {
            withTimeout(10_000) { entered.await() }
            block()
        } finally {
            release.complete(Unit)
            withTimeout(10_000) { holder.await() }
        }
    }

    private suspend fun queuedTask(worker: String): TaskSummary = withTimeout(10_000) {
        orchestrator.taskRuntime.tasks.first { summaries ->
            summaries.any { it.role == WorkerKind(worker) && it.state == TaskState.QUEUED }
        }.single { it.role == WorkerKind(worker) && it.state == TaskState.QUEUED }
    }

    @Test fun closeRevokesQueuedNativeRouteBeforeWaiterFinallyWithoutGlobalStop() = runBlocking {
        requireAutomationQueue()
        val generation = GlobalTaskCancellation.generation
        withOccupiedRuntime {
            val routes = CaptureRoutingLifetime(this)
            val route = routes.route { intake.accept(ingress("open Calculator")) }
            val queued = queuedTask("voice-native-frozen")
            routes.stop()
            // No yield/join: cancellation binding, not a late await finally, revokes the task.
            assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
            assertEquals(generation, GlobalTaskCancellation.generation)
            route.join()
            assertEquals(TaskOutcome.CANCELLED, orchestrator.taskRuntime.await(queued.id).outcome)
        }
        assertEquals(1, adapter.actions.size) // holder only; closed route never executes
    }

    @Test fun captureRetirementKeepsQueuedNativeRouteUntilTerminal() = runBlocking {
        requireAutomationQueue()
        lateinit var route: Job
        lateinit var queued: TaskSummary
        withOccupiedRuntime {
            val routes = CaptureRoutingLifetime(this)
            route = routes.route { intake.accept(ingress("open Calculator")) }
            queued = queuedTask("voice-native-frozen")
            val capture = Any()
            var retired = false
            assertTrue(routes.retire(capture, capture) { retired = true })
            assertTrue(retired)
            assertTrue(route.isActive)
            assertEquals(TaskState.QUEUED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
        }
        route.join()
        assertEquals(TaskOutcome.VERIFIED, orchestrator.taskRuntime.await(queued.id).outcome)
        assertEquals(2, adapter.actions.size)
    }

    @Test fun closeRevokesQueuedRetainedRuleWithoutWritingNote() = runBlocking {
        withOccupiedRuntime {
            val routes = CaptureRoutingLifetime(this)
            val route = routes.route { intake.accept(ingress("create note cancelled retained route")) }
            val queued = queuedTask("command-voice")
            routes.stop()
            assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
            route.join()
        }
        assertTrue(db.noteDao().recent(100).isEmpty())
    }

    @Test fun captureRetirementKeepsQueuedRetainedRuleAndPersistsOnce() = runBlocking {
        lateinit var route: Job
        withOccupiedRuntime {
            val routes = CaptureRoutingLifetime(this)
            route = routes.route { intake.accept(ingress("create note retained capture retirement")) }
            queuedTask("command-voice")
            val capture = Any()
            assertTrue(routes.retire(capture, capture) {})
            assertTrue(route.isActive)
        }
        route.join()
        assertEquals(1, db.noteDao().recent(100).size)
    }

    @Test fun closeRevokesQueuedConversationRoute() = runBlocking {
        // 2026-12-19 owner unification: there is no separate voice-conversation worker. The same
        // conversational transcript queues under the command worker (one harness), and Stop must
        // still cancel it before it runs and never publish a result.
        withOccupiedRuntime {
            val routes = CaptureRoutingLifetime(this)
            val route = routes.route { intake.accept(ingress("explain why the sky is blue")) }
            val queued = queuedTask("command-voice")
            routes.stop()
            assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
            route.join()
            assertFalse(orchestrator.taskRuntime.results.value.containsKey(queued.id))
        }
    }

    @Test fun closeDuringActualScopePreparationNeverAdmitsRetainedRule() = runBlocking {
        // Freeze the production preparation boundary; do not replace submitPreparedCommand.
        val field = AgentOrchestrator::class.java.getDeclaredField("preparationMutex").apply { isAccessible = true }
        val mutex = field.get(orchestrator) as kotlinx.coroutines.sync.Mutex
        mutex.lock()
        val routes = CaptureRoutingLifetime(this)
        val started = CompletableDeferred<Unit>()
        val route = routes.route { started.complete(Unit); intake.accept(ingress("create note cancelled preparation")) }
        try {
            started.await()
            yield() // allow intake to reach the held preparation mutex
            assertTrue(route.isActive)
            assertTrue(orchestrator.taskRuntime.tasks.value.isEmpty())
            routes.stop()
        } finally { mutex.unlock() }
        route.join()
        assertTrue(orchestrator.taskRuntime.tasks.value.isEmpty())
        assertTrue(db.noteDao().recent(100).isEmpty())
    }

    @Test fun cancellationAtAdmissionPublicationBeforeIdBindingRevokesNativeRoute() = runBlocking {
        requireAutomationQueue()
        withOccupiedRuntime {
            val request = ingress("open Calculator")
            val purpose = (VoiceRouteCompiler.route(request,
                VoiceRouteEnvironment(true, GlobalTaskCancellation.generation, SystemClock.elapsedRealtime()),
                VoiceAppResolver { AppResolution.Resolved(AppChoice("com.android.calculator2", "Calculator")) }, VoiceReviewGate()) as VoiceRoute.Native).purpose
            var returned = false
            var cancelledBeforeReturn = false
            val submission = async(start = CoroutineStart.LAZY) {
                orchestrator.taskRuntime.submitVoicePurpose(purpose).also { returned = true }
            }
            var acceptedId: TaskId? = null
            // Unconfined observes publish synchronously inside real coordinator admission.
            val observer = launch(Dispatchers.Unconfined) {
                orchestrator.taskRuntime.tasks.collect { summaries ->
                    summaries.singleOrNull { it.state == TaskState.QUEUED }?.let {
                        if (acceptedId == null) {
                            acceptedId = it.id
                            cancelledBeforeReturn = !returned
                            submission.cancel()
                        }
                    }
                }
            }
            try {
                submission.start()
                submission.join()
                assertTrue(cancelledBeforeReturn)
                val id = requireNotNull(acceptedId)
                assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == id }.state)
                assertEquals(TaskOutcome.CANCELLED, orchestrator.taskRuntime.await(id).outcome)
            } finally { observer.cancelAndJoin() }
        }
        assertEquals(1, adapter.actions.size)
    }

    @Test fun closeRevokesAcceptedOwlButtonRouteWithoutGlobalStopOrModelStart() = runBlocking {
        requireAutomationQueue()
        // Permission is a fake token only; no frames/model/device claims are made by this queue test.
        com.unoone.agent.phonecontrol.ScreenshotCapture.installProjection(mock<android.media.projection.MediaProjection>())
        intake.accept(ingress("use owl to open Gmail"))
        val review = requireNotNull(intake.review.value)
        val generation = GlobalTaskCancellation.generation
        withOccupiedRuntime {
            // Holder intake clears reviews, so publish the actual Owl review after it is occupied.
            intake.accept(ingress("use owl to open Gmail"))
            val displayed = requireNotNull(intake.review.value)
            assertNotEquals(review.reviewId, displayed.reviewId)
            val routes = CaptureRoutingLifetime(this)
            val route = routes.route { intake.button(displayed, ReviewDecision.CONFIRM) }
            val queued = queuedTask("owl-screen")
            assertNull(intake.review.value)
            routes.stop()
            assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
            assertEquals(generation, GlobalTaskCancellation.generation)
            route.join()
            assertEquals(TaskOutcome.CANCELLED, orchestrator.taskRuntime.await(queued.id).outcome)
        }
        assertEquals(1, adapter.actions.size)
    }

    @Test fun cancellationAtAdmissionPublicationBeforeIdBindingRevokesOwlApprovalRoute() = runBlocking {
        requireAutomationQueue()
        com.unoone.agent.phonecontrol.ScreenshotCapture.installProjection(mock<android.media.projection.MediaProjection>())
        withOccupiedRuntime {
            intake.accept(ingress("use owl to open Gmail"))
            val displayed = requireNotNull(intake.review.value)
            val route = launch(start = CoroutineStart.LAZY) { intake.button(displayed, ReviewDecision.CONFIRM) }
            var acceptedId: TaskId? = null
            var cancelledDuringPublication = false
            val observer = launch(Dispatchers.Unconfined) {
                orchestrator.taskRuntime.tasks.collect { summaries ->
                    summaries.singleOrNull { it.role == WorkerKind("owl-screen") && it.state == TaskState.QUEUED }?.let {
                        if (acceptedId == null) {
                            acceptedId = it.id
                            // This emission is inside coordinator.submit, before runtime.bind.
                            cancelledDuringPublication = route.isActive
                            route.cancel()
                        }
                    }
                }
            }
            try {
                route.start(); route.join()
                assertTrue(cancelledDuringPublication)
                val id = requireNotNull(acceptedId)
                assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == id }.state)
                assertEquals(TaskOutcome.CANCELLED, orchestrator.taskRuntime.await(id).outcome)
            } finally { observer.cancelAndJoin() }
        }
        assertEquals(1, adapter.actions.size)
    }

    @Test fun retiringOwlApprovalCaptureKeepsAuthorityUntilLaterClose() = runBlocking {
        requireAutomationQueue()
        com.unoone.agent.phonecontrol.ScreenshotCapture.installProjection(mock<android.media.projection.MediaProjection>())
        withOccupiedRuntime {
            intake.accept(ingress("use owl to open Gmail"))
            val displayed = requireNotNull(intake.review.value)
            val routes = CaptureRoutingLifetime(this)
            val route = routes.route { intake.button(displayed, ReviewDecision.CONFIRM) }
            val queued = queuedTask("owl-screen")
            val capture = Any()
            assertTrue(routes.retire(capture, capture) {})
            assertTrue(route.isActive)
            assertEquals(TaskState.QUEUED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
            routes.stop()
            assertEquals(TaskState.CANCELLED, orchestrator.taskRuntime.tasks.value.single { it.id == queued.id }.state)
            route.join()
        }
        assertEquals(1, adapter.actions.size)
    }

    @Test fun restrictedHostNativeRouteNeverDispatches() = runBlocking {
        fixture.context.applicationInfo.flags = fixture.context.applicationInfo.flags and
            android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE.inv()
        intake.accept(ingress("open Gmail"))
        if (!automationBuild) return@runBlocking assertRestrictedRejection()
        assertTrue(adapter.actions.isEmpty())
        assertEquals(TaskOutcome.NEEDS_USER, orchestrator.taskRuntime.results.value.values.single().result.outcome)
    }

}
