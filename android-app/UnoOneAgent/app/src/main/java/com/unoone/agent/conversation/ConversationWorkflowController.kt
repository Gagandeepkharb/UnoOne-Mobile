package com.unoone.agent.conversation

import com.unoone.agent.calendar.*
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.core.runtime.GlobalTaskCancellation
import com.unoone.agent.di.DatabaseProvider
import com.unoone.agent.organizer.*
import com.unoone.agent.personal.*
import com.unoone.agent.providers.*
import com.unoone.agent.storage.entity.*
import com.unoone.agent.task.NativeTaskRuntime
import com.unoone.agent.vaultbridge.VaultConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/** Sensitive fields exist only in memory, never SavedState/Bundle/turns/outbox. */
internal data class ConversationWorkflowState(
    val id: String, val threadId: String, val kind: WorkflowKind, val revision: Long = 0,
    val checkpoint: WorkflowCheckpoint = WorkflowCheckpoint.NEEDS_SELECTION,
    val taskId: String = "", val sourceDigest: String = "", val notice: String = "Choose exact inputs; no action has been approved.",
    val source: ProviderMailContent.Selected? = null, val identity: PersonalExecutionPolicy.Binding? = null,
    val draft: Draft? = null, val review: Review? = null,
    val guardian: com.unoone.agent.core.guardian.Decision? = null,
    val receipts: List<WorkflowStepLinkEntity> = emptyList(), val calendarText: String = "",
    val reminderReview: ReminderNativeReview? = null, val connectionNonce: String? = null, val sensitiveEpoch: Long = 0, val userInstructions: String = "",
    val calendarEditor: CalendarEditorState = CalendarEditorState(),
    val originEpoch: Long = VaultConnection.sessionEpoch(), val originVault: String? = VaultConnection.localVaultId(),
    val inbox: ProviderMailContent.Inbox? = null, val noteDraft: NoteDraft? = null, val noteReview: NoteNativeReview? = null
) {
    val busy: Boolean get() = checkpoint in setOf(WorkflowCheckpoint.READING, WorkflowCheckpoint.GENERATING, WorkflowCheckpoint.RESERVED)
}
internal data class ReminderNativeReview(val title: String, val schedule: ReminderSchedule, val generation: Long,
    val workflowRevision: Long, val dependent: Boolean, val preparedMs: Long, val origin: ReviewSession = ReviewSession.capture())

/** UI reducer/correlation, NOT a scheduler or authority issuer. Existing services own effects. */
internal class ConversationWorkflowController(context: Context, private val scope: CoroutineScope,
    private val runtime: NativeTaskRuntime) {
    private val context = context.applicationContext
    private val database get() = DatabaseProvider.getDatabase(context)
    val provider = ProviderService(context)
    private val calendarProvider: NativeCalendarProvider by lazy { NativeCalendarProvider(this.context) { qualification.qualified() } }
    private val qualificationDelegate = lazy { CalendarQualification(calendarProvider,RoomCalendarProbeJournal(database)) }
    private val qualification: CalendarQualification by qualificationDelegate
    private val nativeCalendarDelegate = lazy { NativeCalendarService(calendarProvider,RoomCalendarJournal(database), qualificationCheck=qualification::requireLatest) }
    private val nativeCalendar by nativeCalendarDelegate
    private fun invalidateNativeCalendar(id: String) { if(nativeCalendarDelegate.isInitialized()) nativeCalendar.invalidate(id); if(qualificationDelegate.isInitialized()) qualification.invalidate(id) }
    private val personal = PersonalAgentService(context)
    private val drafter = ContextualReplyDrafter(runtime)
    private val _states = MutableStateFlow<Map<String, ConversationWorkflowState>>(emptyMap())
    val states = _states.asStateFlow()
    val recoveryError = MutableStateFlow<String?>(null)
    private val jobs = mutableMapOf<String, Job>()
    private val metadataWrites = Mutex()
    private val metadataSequence = java.util.concurrent.atomic.AtomicLong()
    private val metadataVersions = java.util.concurrent.ConcurrentHashMap<String,Long>()
    private val connectionBindings = mutableMapOf<String, Triple<String,Long,Long>>()
    @Volatile private var activeThread: String? = null
    @Volatile private var suspended = false
    @Volatile private var recoveryPending = false
    private var recoveryJob: Job? = null
    private val stopRegistration = GlobalTaskCancellation.register(this) { controller ->
        android.os.Handler(android.os.Looper.getMainLooper()).post { controller.stopAll() }
    }
    fun attachThread(threadId: String?) {
        if(activeThread == threadId) return
        suspendSensitive()
        activeThread = threadId
        recoveryJob?.cancel()
        recoveryPending=threadId!=null
        if(threadId == null) return
        recoveryJob=scope.launch {
            val rows = try { withContext(Dispatchers.IO) { database.conversationWorkflowDao().let { dao ->
                    check(dao.unresolvedCount()<=1000 && dao.orphanOwners()==0 && dao.unknownWorkflows()==0 && dao.unknownLinks()==0) { "Recovery overflow/orphan owner; writes blocked" }
                    val unresolved=dao.unresolved(threadId)
                    check(unresolved.size<=1000) { "Recovery capacity exceeded; retained without replay" }
                    (unresolved+dao.forThread(threadId)).distinctBy { it.id }
                } } }
                catch(e: CancellationException) { throw e }
                catch(_: Exception) { suspended=true; recoveryError.value="Workflow recovery unavailable/over capacity. All writes blocked; retained records require explicit recovery."; return@launch }
            for(row in rows) {
                if(row.id in _states.value) continue
                val kind = runCatching { WorkflowKind.valueOf(row.kind) }.getOrNull() ?: run { recoveryError.value="Unknown retained workflow; writes blocked"; return@launch }
                val checkpoint = runCatching { WorkflowCheckpoint.valueOf(row.checkpoint) }.getOrNull() ?: run { recoveryError.value="Unknown retained checkpoint; writes blocked"; return@launch }
                val links = try { withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(row.id) } }
                    catch(e:CancellationException) { throw e }
                    catch(_:Exception) { recoveryError.value="Receipt recovery failed; writes blocked"; return@launch }
                val restored = if(links.any { it.status == "NEEDS_RECONCILIATION" }) WorkflowCheckpoint.NEEDS_RECONCILIATION else ConversationPolicy.restored(checkpoint)
                _states.value = _states.value + (row.id to ConversationWorkflowState(row.id,row.threadId,kind,row.revision,
                    restored,row.taskId,row.sourceDigest,"Restored checkpoint only. Continue explicitly; reselect private source and review again. No old approval restored.", receipts=links))
            }
            if(activeThread==threadId) recoveryPending=false
        }
    }
    private fun publishState(state: ConversationWorkflowState, persist: Boolean = true) {
        _states.value = _states.value + (state.id to state)
        if(persist) {
            // Metadata only. A monotonically fenced upsert prevents queued older UI checkpoints winning.
            val row = ConversationWorkflowEntity(state.id,state.threadId,state.kind.name,state.revision,state.checkpoint.name,
                state.taskId,state.sourceDigest,System.currentTimeMillis())
            val sequence=metadataSequence.incrementAndGet()
            metadataVersions[row.id]=sequence
            scope.launch(Dispatchers.IO) {
                runCatching {
                    metadataWrites.withLock {
                        if (metadataVersions[row.id] == sequence) {
                            val dao = database.conversationWorkflowDao()
                            database.conversationTurnDao().ensureThread(row.threadId,"Reviewed local workflow",row.updatedAt)
                            dao.insert(row)
                            dao.checkpoint(row.id,row.revision,row.checkpoint,row.taskId,row.sourceDigest,row.updatedAt)
                        }
                    }
                }.onFailure { recoveryError.value="Workflow checkpoint could not be persisted. Writes blocked; retained receipts are not retry authority." }
            }
        }
    }
    fun begin(threadId: String, kind: WorkflowKind, request: String = ""): String {
        val requestGeneration=GlobalTaskCancellation.generation
        check(AgentRuntimeGate.isEnabled()); require(threadId.isNotBlank())
        attachThread(threadId)
        suspended=false
        val existing = _states.value.values.firstOrNull { it.threadId == threadId && it.kind == kind &&
            it.checkpoint !in setOf(WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.SAVED_LOCALLY) }
        if(existing != null && request.isBlank()) return existing.id
        val id = UUID.randomUUID().toString()
        publishState(ConversationWorkflowState(id,threadId,kind, checkpoint=if(kind==WorkflowKind.MAIL_REPLY) WorkflowCheckpoint.NEEDS_SELECTION else WorkflowCheckpoint.NEEDS_CLARIFICATION, userInstructions=request))
        // Low-risk read only from this original foreground request. Auth/permission returns
        // never call this path, and ambiguous dates are not inferred by a model.
        val initial=current(id)
        scope.launch {
        recoveryJob?.join()
        if(recoveryError.value!=null || recoveryPending || current(id).revision!=initial.revision || requestGeneration!=GlobalTaskCancellation.generation || initial.originEpoch!=VaultConnection.sessionEpoch() || activeThread!=threadId) return@launch
        if(kind == WorkflowKind.LOCAL_NOTE && request.isNotBlank()) generateNote(id,request,requestGeneration)
        if(kind == WorkflowKind.MAIL_REPLY && ConversationPolicy.explicitInboxRead(request)) showInbox(id,requestGeneration)
        if(kind == WorkflowKind.LOCAL_CALENDAR && request.isNotBlank()) {
            // 2026-11-14 owner cure: "read my calendar today" is deterministic, not ambiguous —
            // only the named day is model-inferred. Fall straight through to reading today;
            // the READ_CALENDAR consent card still shows until the owner grants it once.
            ConversationPolicy.requestedCalendarDay(request)?.let { (date, zone) -> readCalendar(id,date,zone,requestGeneration) }
                ?: if(Regex("\\btoday\\b", RegexOption.IGNORE_CASE).containsMatchIn(request))
                    readCalendar(id, LocalDate.now().toString(), ZoneId.systemDefault().id, requestGeneration)
                else Unit
        }
        if(kind == WorkflowKind.LOCAL_REMINDER && request.isNotBlank()) {
            ConversationPolicy.requestedReminder(request)?.let { reminder ->
                reviewReminder(id,reminder.title,reminder.date,reminder.time,reminder.zone,false,requestGeneration)
            }
        }
        }
        return id
    }
    fun beginCurrentRequest(text: String): Boolean {
        val kind=ConversationPolicy.routes(text) ?: return false
        val thread=activeThread ?: return false
        begin(thread,kind,text)
        scope.launch(Dispatchers.IO) { runCatching { database.conversationTurnDao().ensureThread(thread,"Reviewed local workflow",System.currentTimeMillis()) } }
        return true
    }
    private fun current(id: String) = checkNotNull(_states.value[id])
    private fun boundary(state: ConversationWorkflowState, bindIdentity: Boolean = false, generation: Long = GlobalTaskCancellation.generation): () -> Unit {
        val epoch = state.originEpoch
        return {
            check(!recoveryPending && recoveryError.value==null && !suspended && AgentRuntimeGate.isEnabled() && generation == GlobalTaskCancellation.generation)
            if(epoch != VaultConnection.sessionEpoch() || state.originVault != VaultConnection.localVaultId() || !VaultConnection.isBridgeAllowed()) {
                suspendSensitive()
                error("Unlock and reselect; original session changed")
            }
            val now = current(state.id)
            check(ConversationPolicy.acceptsCorrelation(state.threadId, activeThread, state.revision, now.revision)) { "Workflow changed or another thread is visible" }
            if(bindIdentity) {
                check(now.sourceDigest == state.sourceDigest && now.source != null &&
                    ConversationPolicy.sourceDigest(now.source) == state.sourceDigest)
                val view = personal.view()
                check(PersonalExecutionPolicy.bind(view) == state.identity && view.conflicts.isEmpty()) { "Personal context changed" }
                val task = view.tasks.single { it.spec.task_id == state.taskId && !it.deleted }
                check(task.status != "CANCELLED" && (task.ownerReplicaId == null || task.ownerReplicaId == view.replicaId))
                check(provider.view().account == state.source?.account) { "Selected account changed" }
            }
        }
    }
    private fun launch(id: String, checkActive: () -> Unit, failure: String, cleanup: () -> Unit = {}, block: suspend () -> Unit) {
        if(jobs[id]?.isActive == true) { cleanup(); return }
        val launchedRevision = current(id).revision
        val job = scope.launch(start=CoroutineStart.LAZY) {
            try { ensureActive(); checkActive(); block() }
            catch(e: CancellationException) { throw e }
            catch(_: OutOfMemoryError) {
                val s=current(id)
                if(s.revision==launchedRevision) publishState(s.copy(checkpoint=if(s.checkpoint==WorkflowCheckpoint.RESERVED) WorkflowCheckpoint.NEEDS_RECONCILIATION else WorkflowCheckpoint.UNAVAILABLE,review=null,guardian=null,
                    notice="Memory unavailable. No fallback/replay. A reserved provider action is uncertain; otherwise manual composition remains available."))
            }
            catch(_: Exception) {
                val s = current(id)
                if(s.revision != launchedRevision) return@launch
                // A reserved action stays uncertain even when an error was pre-dispatch: service is authority.
                val uncertain = s.checkpoint in setOf(WorkflowCheckpoint.RESERVED,WorkflowCheckpoint.NEEDS_RECONCILIATION) || s.receipts.any { it.status=="NEEDS_RECONCILIATION" }
                val links = if(uncertain) withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) } else s.receipts
                val boundaryLost=runCatching { checkActive() }.isFailure
                val safe=if(boundaryLost) s.copy(calendarEditor=CalendarEditorState(),source=null,draft=null,noteDraft=null,noteReview=null,inbox=null,identity=null,userInstructions="",calendarText="",reminderReview=null,sensitiveEpoch=s.sensitiveEpoch+1) else s
                publishState(safe.copy(receipts=links,checkpoint=if(uncertain) WorkflowCheckpoint.NEEDS_RECONCILIATION else WorkflowCheckpoint.UNAVAILABLE,
                    notice=if(uncertain) "Outcome unknown. Do not repeat. Inspect the exact linked receipt; no automatic retry." else failure,
                    review=null,guardian=null))
            }
        }
        job.invokeOnCompletion { cleanup() }
        jobs[id] = job; job.start()
    }
    fun continueFromGesture(id: String) {
        val old=current(id); val s=old.copy(originEpoch=VaultConnection.sessionEpoch(),originVault=VaultConnection.localVaultId(),source=null,draft=null,noteDraft=null,noteReview=null,review=null,guardian=null,reminderReview=null,calendarEditor=CalendarEditorState(),inbox=null,identity=null)
        if(s.busy || s.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION || (s.kind in setOf(WorkflowKind.LOCAL_NOTE,WorkflowKind.LOCAL_CALENDAR_WRITE) && s.checkpoint==WorkflowCheckpoint.SAVED_LOCALLY)) return
        suspended=false
        publishState(s)
        val guard=boundary(s)
        try {
            guard()
            val status = if(s.kind==WorkflowKind.MAIL_REPLY) provider.connectedStatus() else null
            val next = when(s.kind) {
                WorkflowKind.MAIL_REPLY -> if(status?.authorization?.startsWith("TOKEN_PRESENT")==true) WorkflowCheckpoint.NEEDS_SELECTION else WorkflowCheckpoint.NEEDS_CONNECTION
                WorkflowKind.LOCAL_CALENDAR_WRITE -> if(nativeCalendar.provider.canRead() && nativeCalendar.provider.canWrite()) WorkflowCheckpoint.NEEDS_CLARIFICATION else WorkflowCheckpoint.NEEDS_PERMISSION
                WorkflowKind.LOCAL_CALENDAR -> if(ContextCompat.checkSelfPermission(context,Manifest.permission.READ_CALENDAR)==PackageManager.PERMISSION_GRANTED) WorkflowCheckpoint.NEEDS_CLARIFICATION else WorkflowCheckpoint.NEEDS_PERMISSION
                WorkflowKind.LOCAL_REMINDER, WorkflowKind.LOCAL_NOTE -> WorkflowCheckpoint.NEEDS_CLARIFICATION
            }
            invalidateNativeCalendar(id)
            publishState(s.copy(revision=s.revision+1,checkpoint=next,calendarEditor=CalendarEditorState(),source=null,draft=null,noteDraft=null,noteReview=null,identity=null,review=null,guardian=null,inbox=null,
                notice=when(next) { WorkflowCheckpoint.NEEDS_SELECTION -> "Choose Show inbox to read up to five Google messages, then choose one to reply to. Nothing sent."; WorkflowCheckpoint.NEEDS_CONNECTION -> "Connect Google to read messages. Return here and press Continue; no request will replay."; else -> "Access checked. Choose the exact calendar/day/event or reminder details below; nothing replayed." }))
        } catch(_:Exception) { publishState(s.copy(checkpoint=WorkflowCheckpoint.UNAVAILABLE,notice="Unlock/enable UnoOne and Continue explicitly.")) }
    }
    fun connectionStarted(id: String): String {
        val s=current(id); check(!s.busy)
        val nonce=UUID.randomUUID().toString()
        invalidateNativeCalendar(id)
        connectionBindings.clear()
        connectionBindings[nonce] = Triple(s.threadId,VaultConnection.sessionEpoch(),GlobalTaskCancellation.generation)
        publishState(s.copy(revision=s.revision+1,checkpoint=if(s.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION || s.receipts.any { it.status=="NEEDS_RECONCILIATION" }) WorkflowCheckpoint.NEEDS_RECONCILIATION else WorkflowCheckpoint.NEEDS_CONNECTION,connectionNonce=nonce,calendarEditor=CalendarEditorState(),
            source=null,draft=null,noteDraft=null,noteReview=null,review=null,guardian=null,inbox=null,notice="Connection/permission handoff only. Return requires Continue."))
        return nonce
    }
    /** Callback can only change an inert checkpoint; it never reads or generates. */
    fun connectionReturned(id: String, nonce: String) {
        val s=current(id)
        val binding=connectionBindings.remove(nonce) ?: return
        if(s.connectionNonce != nonce || binding.first != activeThread || binding.second != VaultConnection.sessionEpoch() || binding.third != GlobalTaskCancellation.generation) return
        publishState(s.copy(revision=s.revision+1,checkpoint=ConversationPolicy.returned(true,s.checkpoint),connectionNonce=null,
            notice="Access return received. No command replayed. Press Continue, then explicitly review the remaining step."))
    }
    fun tasks(): List<Pair<String,String>> = personal.view().let { v -> if(v.conflicts.isNotEmpty()) emptyList() else
        v.tasks.filter { !it.deleted && it.status!="CANCELLED" && (it.ownerReplicaId==null || it.ownerReplicaId==v.replicaId) }.map { it.spec.task_id to it.spec.goal } }
    fun invalidateSelection(id: String) {
        val s=current(id); if(s.busy || s.source==null) return
        publishState(s.copy(revision=s.revision+1,source=null,draft=null,noteDraft=null,noteReview=null,identity=null,review=null,guardian=null,
            checkpoint=WorkflowCheckpoint.NEEDS_SELECTION,notice="Selection changed; read the selected message afresh. Previous approval invalid."))
    }
    fun showInbox(id: String, requestGeneration: Long = GlobalTaskCancellation.generation) {
        val old=current(id)
        if(old.busy || old.checkpoint in setOf(WorkflowCheckpoint.CONTINUE_REQUIRED,WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.NEEDS_RECONCILIATION)) return
        val s=old.copy(revision=old.revision+1,checkpoint=WorkflowCheckpoint.READING,inbox=null,source=null,draft=null,noteDraft=null,noteReview=null,identity=null,review=null,guardian=null,sourceDigest="")
        publishState(s)
        val base=boundary(s,generation=requestGeneration)
        val account=try {
            base()
            val status=provider.connectedStatus()
            check(status.authorization.startsWith("TOKEN_PRESENT"))
            checkNotNull(status.account)
        } catch(_:Exception) {
            publishState(s.copy(checkpoint=WorkflowCheckpoint.NEEDS_CONNECTION,notice="Unlock and connect Google with read access, then explicitly Continue. No inbox data was read.")); return
        }
        val guard = { base(); check(provider.view().account == account) { "Google account changed; select again" } }
        val ticket=provider.captureRequest(guard) // original gesture/root, before every queued batch read
        launch(id,guard,"Inbox unavailable. Google access may be expired/denied, or the network failed. Check Connected apps and explicitly retry; no messages fabricated.",cleanup=ticket::close) {
            val inbox=withContext(Dispatchers.IO) { guard(); provider.readInbox(ticket,account) }
            guard()
            publishState(s.copy(inbox=inbox,checkpoint=WorkflowCheckpoint.NEEDS_SELECTION,
                notice=if(inbox.rows.isEmpty()) "Google returned no messages in this bounded INBOX list. This is not a claim that all mail is empty."
                else "Read ${inbox.rows.size} Google inbox entries at most. Choose one message below. No attachments, thread expansion, pagination, or sending."))
        }
    }
    /** Explicit native row gesture; never accept an arbitrary ID as user-facing selection.
     * Creates only a fixed, inert review task if needed via PersonalAgent's existing API. */
    fun readSelected(id: String, messageId: String, draftLocally: Boolean, instructions: String) {
        val requestGeneration=GlobalTaskCancellation.generation
        val old=current(id)
        if(old.busy || old.checkpoint in setOf(WorkflowCheckpoint.CONTINUE_REQUIRED,WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.NEEDS_RECONCILIATION)) return
        val listed=checkNotNull(old.inbox) { "Show inbox and choose a message first" }
        ProviderMailContent.selectedInboxRow(listed,messageId,listed.account)
        val s=old.copy(revision=old.revision+1,checkpoint=WorkflowCheckpoint.READING,
            source=null,draft=null,noteDraft=null,noteReview=null,review=null,guardian=null,identity=null,sourceDigest="")
        publishState(s)
        val base=boundary(s,generation=requestGeneration)
        val guard = { base(); check(provider.view().account == listed.account) { "Account changed; refresh inbox" } }
        val ticket=provider.captureRequest(guard)
        launch(id,guard,"Could not read/draft this message. Check Google access and your Personal agent profile. No reply was fabricated or sent.",cleanup=ticket::close) {
            val loaded=withContext(Dispatchers.IO) {
                guard()
                val source=ConversationPolicy.boundedSource(ProviderMailContent.selected(listed.account,"INBOX",provider.read(ticket,"MESSAGE","INBOX",id=messageId,expectedAccount=listed.account)))
                require(source.id==messageId && source.body.isNotBlank()) { "No supported text body" }
                ProviderMailContent.replyRecipient(source)
                guard()
                source
            }
            guard()
            // Explicit row button discloses this metadata creation. Fixed goal + empty draft:
            // neither original request nor mail/model content enters the shared personal ledger.
            val identityAndTask=withContext(Dispatchers.IO) {
                personal.withStore { store ->
                    guard()
                    val view=store.load().view()
                    val existing=view.tasks.singleOrNull { it.spec.task_id==s.taskId && !it.deleted && it.status !in setOf("CANCELLED","VERIFIED") && (it.ownerReplicaId==null || it.ownerReplicaId==view.replicaId) }
                    require(view.conflicts.isEmpty() && !view.persona.deleted) { "Review Personal agent profile" }
                    val updated = if(existing!=null) view else {
                        val request=ConversationPolicy.reviewTaskRequest(view,explicitSelection=true)
                        guard()
                        personal.mutate(request)
                    }
                    guard()
                    val task=existing ?: updated.tasks.single { candidate -> view.tasks.none { it.spec.task_id==candidate.spec.task_id } }
                    PersonalExecutionPolicy.bind(updated) to task.spec.task_id
                }
            }
            guard()
            val draft=Draft(listOf(ProviderMailContent.replyRecipient(loaded)),
                if(loaded.subject.startsWith("Re:",true)) loaded.subject else "Re: ${loaded.subject}","",
                Reply(loaded.thread,loaded.messageId,(loaded.references+" "+loaded.messageId).trim()))
            val ready=s.copy(taskId=identityAndTask.second,source=loaded,sourceDigest=ConversationPolicy.sourceDigest(loaded),identity=identityAndTask.first,draft=draft,
                checkpoint=WorkflowCheckpoint.READY_FOR_LOCAL_DRAFT,notice="Read this Google message afresh. Review-only task metadata recorded; not accepted and no send/save authority. Source and draft remain private to this foreground.")
            publishState(ready)
            if(draftLocally) {
                // Retain the original gesture/session/generation across read -> model queue.
                // boundary() here alone would capture a new generation after a global Stop.
                val identityGuard=boundary(ready,true)
                val draftGuard={ guard(); identityGuard() }
                draftGuard()
                publishState(ready.copy(checkpoint=WorkflowCheckpoint.GENERATING))
                try {
                    val body=drafter.draft(loaded,instructions.ifBlank { "Propose a reply to the selected email. Do not invent commitments or facts." },draftGuard)
                    draftGuard()
                    publishState(ready.copy(checkpoint=WorkflowCheckpoint.DRAFT_AVAILABLE,draft=draft.copy(body=body),notice="Local-model draft, not verified facts. Review recipients, subject and full body. Nothing saved to Google or sent."))
                } catch(e:CancellationException) { throw e }
                catch(_:Exception) {
                    draftGuard()
                    publishState(ready.copy(checkpoint=WorkflowCheckpoint.READY_FOR_LOCAL_DRAFT,notice="Message read, but the local model is unavailable or failed. No placeholder/fallback reply. Write a manual body below or explicitly retry local generation."))
                }
            }
        }
    }
    fun generate(id: String, instructions: String) {
        val old=current(id); if(old.busy || old.source==null || old.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION) return
        val s=old.copy(revision=old.revision+1)
        val guard=boundary(s,true)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.GENERATING,review=null,guardian=null))
        launch(id,guard,"Local model unavailable/failed or source changed. No fallback. Edit a manual body or explicitly retry.") {
            val body=drafter.draft(checkNotNull(s.source),instructions,guard)
            guard()
            publishState(s.copy(checkpoint=WorkflowCheckpoint.DRAFT_AVAILABLE,draft=checkNotNull(s.draft).copy(body=body),
                notice="Unverified local-model reply body. Review every field; generation is not saving or sending."))
        }
    }
    fun edit(id: String, recipients: String, subject: String, body: String) {
        val s=current(id); if(s.busy || s.draft==null || s.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION) return
        if(listOf(recipients,subject,body).any { !EditableTextPolicy.fits(it) }) { publishState(s.copy(notice=EditableTextPolicy.ERROR)); return }
        publishState(s.copy(revision=s.revision+1,draft=s.draft.copy(to=recipients.split(',').map(String::trim).filter(String::isNotBlank),subject=subject,body=body),
            review=null,guardian=null,checkpoint=WorkflowCheckpoint.DRAFT_AVAILABLE,notice="Edited locally. All earlier approvals invalid; prepare a fresh exact review."))
    }
    /** Recomputed by ProviderService at prepare/commit/each dispatch check, never only UI. */
    private fun sourceBinding(s: ConversationWorkflowState): ReplySourceBinding {
        val identity=checkNotNull(s.identity); val source=checkNotNull(s.source)
        return ReplySourceBinding(s.id,s.threadId,s.taskId,identity.agentId,identity.personId,identity.replicaId,
            identity.personaRevision,identity.ledgerRevision,s.revision,source.account,source.folder,source.id,
            ConversationPolicy.sourceDigest(source),checkNotNull(s.draft?.reply))
    }
    fun prepare(id: String, send: Boolean) {
        val s=current(id); if(s.busy || s.draft==null || s.source==null || s.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION) return
        if(s.receipts.any { it.stepId == if(send) "mail_send" else "mail_save" }) return
        val guard=boundary(s,true); val ticket=provider.captureRequest(guard)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.READING,review=null,guardian=null))
        launch(id,guard,"Cannot prepare this source/context. Reselect, edit and review; no provider effect occurred.") {
            try {
                val review=withContext(Dispatchers.IO) {
                    guard(); val identity=checkNotNull(s.identity); val source=checkNotNull(s.source); val draft=checkNotNull(s.draft)
                    require(draft.body.isNotBlank())
                    val binding=sourceBinding(s)
                    val r=Review(UUID.randomUUID().toString(),s.taskId,source.account,source.folder,identity.replicaId,System.currentTimeMillis(),
                        if(send) ProviderMutation.Send(draft) else ProviderMutation.SaveDraft(draft),binding)
                    provider.prepareBound(ticket,r) {
                        guard()
                        require(r.source_binding == sourceBinding(current(id))) { "Native selected source/context binding changed" }
                        require(draft == current(id).draft) { "Exact native body/recipients changed; review again" }
                    }
                    r to provider.guardianPreview(ticket,r.operation_id)
                }
                guard()
                publishState(s.copy(checkpoint=WorkflowCheckpoint.EXACT_REVIEW,review=review.first,guardian=review.second,
                    notice="Exact encrypted device-local review retained. This is not approval; separately confirm once below."))
                // ticket belongs to ProviderService until confirm or Stop; no close here.
            } catch(e:Exception) { ticket.close(); throw e }
        }
    }
    fun confirm(id: String, fingerprint: String?) {
        val s=current(id); val review=s.review ?: return
        if(s.checkpoint!=WorkflowCheckpoint.EXACT_REVIEW || s.busy) return
        val guard=boundary(s,true)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.RESERVED,notice="Dispatch may be in progress. Interruption means uncertain, never automatic retry."))
        launch(id,guard,"Exact confirmation failed; open a fresh review.") {
            val step=if(review.mutation is ProviderMutation.Send) "mail_send" else "mail_save"
            val dao=database.conversationWorkflowDao()
            withContext(Dispatchers.IO) {
                guard()
                metadataWrites.withLock {
                    WorkflowReservationStore.reserve(database,
                        ConversationWorkflowEntity(id,s.threadId,s.kind.name,s.revision,WorkflowCheckpoint.RESERVED.name,s.taskId,s.sourceDigest,System.currentTimeMillis()),
                        WorkflowStepLinkEntity(id,step,"PROVIDER",review.operation_id,"NEEDS_RECONCILIATION",review.digest(),System.currentTimeMillis()),guard)
                }
            }

            val receipt=withContext(Dispatchers.IO) { guard(); provider.commit(review.operation_id,review.digest(),fingerprint) }
            withContext(Dispatchers.IO) { dao.recordStatus(id,step,receipt.operation_id,receipt.status.name,System.currentTimeMillis()) }
            guard()
            val links=withContext(Dispatchers.IO) { dao.links(id) }
            publishState(s.copy(checkpoint=when(receipt.status) { CommitStatus.VERIFIED -> WorkflowCheckpoint.VERIFIED; CommitStatus.REJECTED -> WorkflowCheckpoint.UNAVAILABLE; else -> WorkflowCheckpoint.NEEDS_RECONCILIATION },
                review=null,guardian=null,receipts=links,notice="${if(step=="mail_send") "Send" else "Provider draft save"}: ${receipt.status}. ${receipt.detail} No calendar or reminder was executed."))
        }
    }
    /** Explicit local-store inspection resolves a correlation reservation that never reached
     * the provider's durable dispatch reservation. It never renews or replays confirmation. */
    private fun inspectionState(id: String): ConversationWorkflowState {
        val s=current(id)
        check(!s.busy)
        invalidateNativeCalendar(id)
        return s.copy(originEpoch=VaultConnection.sessionEpoch(),originVault=VaultConnection.localVaultId(),revision=s.revision+1,
            source=null,draft=null,noteDraft=null,noteReview=null,review=null,guardian=null,reminderReview=null,inbox=null,identity=null,calendarEditor=CalendarEditorState())
            .also { publishState(it) }
    }
    fun inspectReservation(id: String) {
        if(current(id).busy) return
        val s=inspectionState(id)
        suspended=false
        val guard=boundary(s)
        launch(id,guard,"Protected receipt unavailable. Keep uncertain; do not resend.") {
            val links=withContext(Dispatchers.IO) {
                guard()
                val providerState=provider.view()
                val entries=providerState.prepared
                val dao=database.conversationWorkflowDao()
                dao.links(id).filter { it.kind=="PROVIDER" && it.status=="NEEDS_RECONCILIATION" }.forEach { link ->
                    val entry=entries.singleOrNull { it.review.operation_id==link.receiptId && it.digest==link.reviewDigest }
                    val discarded=providerState.discarded.any { it.operationId==link.receiptId && it.digest==link.reviewDigest }
                    val status=if(discarded) "REJECTED_NO_DISPATCH" else ConversationPolicy.inspectedReservation(entry?.status,entry?.receipt?.status==CommitStatus.VERIFIED)
                    guard()
                    if(status!="NEEDS_RECONCILIATION") dao.recordStatus(id,link.stepId,link.receiptId,status,System.currentTimeMillis())
                }
                guard(); dao.links(id)
            }
            guard()
            val unresolved=links.any { it.status=="NEEDS_RECONCILIATION" }
            publishState(s.copy(receipts=links,checkpoint=if(unresolved) WorkflowCheckpoint.NEEDS_RECONCILIATION
                else if(links.any { it.status=="VERIFIED" }) WorkflowCheckpoint.VERIFIED else WorkflowCheckpoint.UNAVAILABLE,
                notice=if(unresolved) "Dispatch remains uncertain. Exact provider readback required; no retry."
                else "Local reservation inspected. VERIFIED receipts retained; REJECTED_NO_DISPATCH means no provider dispatch reservation was made. No action replayed. For a rejected step, Stop and start a new workflow with fresh review."))
        }
    }
    fun reconcile(id: String, providerId: String) {
        if(current(id).busy) return
        val s=inspectionState(id)
        suspended=false
        val link=s.receipts.firstOrNull { it.kind=="PROVIDER" && it.status=="NEEDS_RECONCILIATION" } ?: return
        val guard=boundary(s); val ticket=provider.captureRequest(guard)
        launch(id,guard,"Reconciliation did not verify the exact effect. Never resend blindly.") {
            try {
                val receipt=withContext(Dispatchers.IO) { provider.reconcile(ticket,link.receiptId,providerId) }
                withContext(Dispatchers.IO) { database.conversationWorkflowDao().recordStatus(id,link.stepId,link.receiptId,receipt.status.name,System.currentTimeMillis()) }
                guard()
                val links=withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) }
                publishState(s.copy(checkpoint=WorkflowCheckpoint.VERIFIED,receipts=links,notice="Exact provider readback VERIFIED. No retry or other effect performed."))
            } finally { ticket.close() }
        }
    }
    fun reviewReminder(id: String, title: String, date: String, time: String, zone: String, dependent: Boolean, capturedGeneration: Long = GlobalTaskCancellation.generation) {
        val old=current(id); val s=old.copy(originEpoch=VaultConnection.sessionEpoch(),originVault=VaultConnection.localVaultId(),source=null,draft=null,noteDraft=null,noteReview=null,review=null,guardian=null,reminderReview=null,calendarEditor=CalendarEditorState(),inbox=null,identity=null)
        if(s.busy || s.checkpoint==WorkflowCheckpoint.NEEDS_RECONCILIATION) return
        try {
            boundary(s)()
            check(ConversationPolicy.dependencySatisfied(dependent,s.receipts.filter { it.stepId=="mail_send" }.map { it.status })) { "Verified send required" }
            val schedule=ReminderPolicy.parse(date,time,zone,"NONE"); val clean=ReminderPolicy.title(title)
            require(schedule.first().toInstant().toEpochMilli() > System.currentTimeMillis())
            val rev=s.revision+1
            check(capturedGeneration==GlobalTaskCancellation.generation)
            publishState(s.copy(revision=rev,checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,review=null,guardian=null,
                reminderReview=ReminderNativeReview(clean,schedule,capturedGeneration,rev,dependent,System.currentTimeMillis()),
                notice="Review exact local reminder. DST overlap uses earlier offset; gap shifts forward. No automatic no-response check or mail send."))
        } catch(_:Exception) { publishState(s.copy(reminderReview=null,notice="Enter explicit future YYYY-MM-DD, HH:mm and IANA zone. Relative/model dates are not authority. Dependent follow-up needs VERIFIED send.")) }
    }
    fun invalidateReminder(id: String) { val s=current(id); if(!s.busy && s.reminderReview!=null) publishState(s.copy(revision=s.revision+1,reminderReview=null)) }
    fun saveReminder(id: String) {
        val s=current(id); val r=s.reminderReview ?: return; if(s.busy) return
        val base=boundary(s,generation=r.generation)
        val guard = {
            base(); r.origin.requireCurrent()
            val current=current(id)
            ReminderWorkflowPolicy.requireCurrent(r,current.reminderReview,current.revision,GlobalTaskCancellation.generation,
                current.receipts.filter { it.stepId=="mail_send" }.map { it.status },System.currentTimeMillis())
        }
        publishState(s.copy(checkpoint=WorkflowCheckpoint.READING))
        launch(id,guard,"Local reminder save not confirmed. Reopen/check the linked receipt; no delivery or completion claimed.") {
            check(r.workflowRevision==s.revision && System.currentTimeMillis()-r.preparedMs in 0 until REVIEW_TTL)
            check(ConversationPolicy.dependencySatisfied(r.dependent,s.receipts.filter { it.stepId=="mail_send" }.map { it.status }))
            withContext(Dispatchers.IO) { metadataWrites.withLock {
                WorkflowReservationStore.checkpoint(database,
                    ConversationWorkflowEntity(id,s.threadId,s.kind.name,s.revision,WorkflowCheckpoint.RESERVED.name,s.taskId,s.sourceDigest,System.currentTimeMillis()),guard)
            } }
            val receipt=LocalOrganizer(context,database).saveWorkflowStep(id,"follow_up",r.title,r.schedule,r.generation,guard)
            guard(); val links=withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) }
            publishState(s.copy(checkpoint=WorkflowCheckpoint.SAVED_LOCALLY,reminderReview=null,receipts=links,notice=receipt.detail))
        }
    }
    fun generateNote(id: String, request: String, generation: Long = GlobalTaskCancellation.generation) {
        val s=current(id)
        if(s.kind!=WorkflowKind.LOCAL_NOTE || s.busy || s.checkpoint in setOf(WorkflowCheckpoint.NEEDS_RECONCILIATION,WorkflowCheckpoint.SAVED_LOCALLY,WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.CONTINUE_REQUIRED)) return
        val guard=boundary(s,generation=generation)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.GENERATING,noteDraft=null,noteReview=null))
        launch(id,guard,"Local note draft unavailable. Check the installed selected model; no cloud, parser or saved-note fallback.") {
            val body=drafter.note(request,guard)
            guard()
            publishState(s.copy(checkpoint=WorkflowCheckpoint.DRAFT_AVAILABLE,noteDraft=NoteDraft("Local draft",body),noteReview=null,
                notice="Unverified local draft only — not saved. Edit, then review the full exact note before approving."))
        }
    }
    fun editNote(id: String, title: String, body: String) {
        val s=current(id); if(s.kind!=WorkflowKind.LOCAL_NOTE || s.busy || s.checkpoint in setOf(WorkflowCheckpoint.NEEDS_RECONCILIATION,WorkflowCheckpoint.SAVED_LOCALLY)) return
        boundary(s)()
        if(!EditableTextPolicy.fits(title) || !EditableTextPolicy.fits(body)) { publishState(s.copy(notice=EditableTextPolicy.ERROR)); return }
        publishState(s.copy(revision=s.revision+1,noteDraft=NoteDraft(title,body),
            noteReview=null,checkpoint=WorkflowCheckpoint.DRAFT_AVAILABLE))
    }
    fun reviewNote(id: String) {
        val s=current(id); if(s.busy || s.kind!=WorkflowKind.LOCAL_NOTE || s.checkpoint!=WorkflowCheckpoint.DRAFT_AVAILABLE) return
        boundary(s)()
        val review=NoteWorkflowPolicy.review(id,s.threadId,s.revision,checkNotNull(s.noteDraft),GlobalTaskCancellation.generation,System.currentTimeMillis())
        publishState(s.copy(noteReview=review,checkpoint=WorkflowCheckpoint.EXACT_REVIEW))
    }
    fun saveNote(id: String, expectedDigest: String) {
        val s=current(id); val review=s.noteReview ?: return
        if(s.busy || s.kind!=WorkflowKind.LOCAL_NOTE || s.checkpoint!=WorkflowCheckpoint.EXACT_REVIEW) return
        val base=boundary(s,generation=review.generation)
        fun guard() {
            base(); val now=current(id)
            check(now.noteReview==review && expectedDigest==review.digest)
            NoteWorkflowPolicy.requireCurrent(review,activeThread,now.revision,now.noteDraft,GlobalTaskCancellation.generation,System.currentTimeMillis())
        }
        guard()
        publishState(s.copy(checkpoint=WorkflowCheckpoint.RESERVED,notice="Saving exact reviewed note; do not retry until receipt is inspected."))
        launch(id,::guard,"Note save not confirmed. Inspect linked local receipt; no automatic retry.") {
            // Flush the inert reservation before admission. Process death cannot restore save authority.
            withContext(Dispatchers.IO) {
                metadataWrites.withLock {
                    WorkflowReservationStore.checkpoint(database,
                        ConversationWorkflowEntity(id,s.threadId,s.kind.name,s.revision,WorkflowCheckpoint.RESERVED.name,"","",System.currentTimeMillis()),::guard)
                }
            }
            val owner=com.unoone.agent.task.NativeCommandAuthority(false,currentCoroutineContext()[Job])
            var task: com.unoone.agent.core.task.TaskId?=null
            try {
                val accepted=runtime.submitReviewedNote(database,review) { check(owner.isActive); guard() } as? com.unoone.agent.core.task.Admission.Accepted
                    ?: error("Note save admission refused")
                task=accepted.taskId; owner.bind(accepted.taskId) { runtime.cancelTask(it); Unit }
                val result=runtime.await(accepted.taskId)
                guard(); check(result.outcome==com.unoone.agent.core.task.TaskOutcome.RESPONDED)
                val links=withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) }
                val link=links.single { it.stepId==NoteWorkflowPolicy.STEP && it.kind=="NOTE" && it.reviewDigest==review.digest }
                guard()
                publishState(s.copy(checkpoint=WorkflowCheckpoint.SAVED_LOCALLY,noteReview=null,receipts=links,
                    notice="Note saved locally and exact content read back. Note ID: ${link.receiptId}. Not a reminder, sent message or delivered action."))
            } finally { task?.let { runtime.cancelTask(it); runtime.discardPersonalOutput(it) }; owner.close() }
        }
    }
    fun inspectNote(id: String) {
        if(current(id).kind!=WorkflowKind.LOCAL_NOTE || current(id).busy) return
        val s=inspectionState(id)
        suspended=false
        val guard=boundary(s)
        launch(id,guard,"Local note receipt is not confirmed. Keep this workflow uncertain; do not retry save.") {
            val pair=withContext(Dispatchers.IO) {
                guard()
                val link=checkNotNull(database.conversationWorkflowDao().link(id,NoteWorkflowPolicy.STEP))
                check(link.kind=="NOTE" && link.status=="SAVED_LOCALLY")
                val row=checkNotNull(database.noteDao().getById(link.receiptId.toLong()))
                // Full current contents are displayed; an edited note is not represented as original exact content.
                link to row
            }
            guard()
            publishState(s.copy(checkpoint=WorkflowCheckpoint.SAVED_LOCALLY,noteReview=null,
                noteDraft=NoteDraft(pair.second.title,pair.second.content),receipts=listOf(pair.first),
                notice="Linked note exists: ${pair.first.receiptId}. Current stored contents shown (may have been edited in Notes). No save replayed."))
        }
    }

    private fun calendarEditable(s: ConversationWorkflowState): Boolean = s.kind==WorkflowKind.LOCAL_CALENDAR_WRITE && !s.busy &&
        s.checkpoint !in setOf(WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.CONTINUE_REQUIRED,WorkflowCheckpoint.SAVED_LOCALLY,WorkflowCheckpoint.NEEDS_RECONCILIATION)
    fun calendarReadReady() = ContextCompat.checkSelfPermission(context,Manifest.permission.READ_CALENDAR)==PackageManager.PERMISSION_GRANTED
    fun calendarWriteReady() = ContextCompat.checkSelfPermission(context,Manifest.permission.WRITE_CALENDAR)==PackageManager.PERMISSION_GRANTED
    fun calendarPermissionStarted(id: String, write: Boolean): String {
        val s=current(id)
        require(s.kind==WorkflowKind.LOCAL_CALENDAR_WRITE && !s.busy)
        if(write) require(calendarEditable(s)) { "Continue the explicit calendar-write request first" }
        return connectionStarted(id)
    }
    fun loadNativeCalendars(id: String) {
        val old=current(id); if(!calendarEditable(old)) return
        invalidateNativeCalendar(id)
        val s=old.copy(revision=old.revision+1,calendarEditor=CalendarEditorState())
        val guard=boundary(s); publishState(s.copy(checkpoint=WorkflowCheckpoint.READING))
        launch(id,guard,"Cannot list writable device calendars. Grant READ access and Continue; no default calendar is selected.") {
            val calendars=withContext(Dispatchers.IO) { nativeCalendar.provider.calendars(guard) }
            guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.NEEDS_SELECTION,calendarEditor=CalendarEditorState(calendars=calendars),
                notice=if(calendars.isEmpty()) "No writable calendar exists on this device. Add one in your device calendar app; no account/calendar is invented." else "Choose one actual writable calendar/account below. OS permission is not approval."))
        }
    }
    fun selectNativeCalendar(id: String, calendarId: Long) {
        val s=current(id); if(!calendarEditable(s)) return
        boundary(s)(); val selected=s.calendarEditor.calendars.single { it.id==calendarId }
        invalidateNativeCalendar(id)
        publishState(s.copy(revision=s.revision+1,checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,
            calendarEditor=CalendarEditorState(calendars=s.calendarEditor.calendars,selected=selected),notice="Selected ${selected.name} / ${selected.account}. Enter exact times; no invitations or recurrence."))
    }
    fun invalidateCalendarReview(id: String) {
        val s=current(id); if(!calendarEditable(s)) return
        invalidateNativeCalendar(id)
        if(s.calendarEditor.review!=null || s.calendarEditor.probeReview!=null || s.calendarEditor.availability!=null) publishState(s.copy(revision=s.revision+1,
            checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,calendarEditor=s.calendarEditor.copy(probeReview=null,review=null,availability=null)))
    }
    fun selectNativeEvent(id: String, eventId: Long?) {
        val s=current(id); if(!calendarEditable(s)) return
        boundary(s)(); invalidateNativeCalendar(id)
        val original=eventId?.let { value -> s.calendarEditor.events.single { it.id==value } }
        publishState(s.copy(revision=s.revision+1,checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,
            calendarEditor=s.calendarEditor.copy(original=original,probeReview=null,review=null,availability=null),notice=if(original==null) "Create a new single timed event." else "Editing selected event ${original.id}; unmodified fields are preserved. Changed/recurring/invited records are refused."))
    }
    fun listNativeEvents(id: String, date: String, zone: String) {
        val old=current(id); if(!calendarEditable(old)) return
        val selected=old.calendarEditor.selected ?: return
        val day=java.time.LocalDate.parse(date); val z=java.time.ZoneId.of(zone)
        val from=day.atStartOfDay(z).toInstant().toEpochMilli(); val until=day.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
        invalidateNativeCalendar(id)
        val s=old.copy(revision=old.revision+1,calendarEditor=old.calendarEditor.copy(events=emptyList(),original=null,probeReview=null,review=null,availability=null))
        val guard=boundary(s); publishState(s.copy(checkpoint=WorkflowCheckpoint.READING))
        launch(id,guard,"Event selection unavailable. No record changed; narrow the day or check READ permission.") {
            val events=withContext(Dispatchers.IO) { nativeCalendar.provider.events(selected,from,until,guard) }
            guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,calendarEditor=s.calendarEditor.copy(events=events),
                notice="Choose an actual event row to edit. Only supported single timed, non-attendee records are listed; not an availability query."))
        }
    }
    fun checkNativeAvailability(id: String, fields: CalendarFields) {
        val old=current(id); if(!calendarEditable(old)) return
        val selected=old.calendarEditor.selected ?: return
        invalidateNativeCalendar(id)
        val s=old.copy(revision=old.revision+1,calendarEditor=old.calendarEditor.copy(probeReview=null,review=null,availability=null))
        val guard=boundary(s); publishState(s.copy(checkpoint=WorkflowCheckpoint.READING))
        launch(id,guard,"Availability unknown. No complete bounded snapshot; never assume free.") {
            fields.validate()
            val z=java.time.ZoneId.of(fields.zone); val day=java.time.Instant.ofEpochMilli(fields.start).atZone(z).toLocalDate()
            val from=day.atStartOfDay(z).toInstant().toEpochMilli()
            val until=java.time.Instant.ofEpochMilli(fields.end-1).atZone(z).toLocalDate().plusDays(1).atStartOfDay(z).toInstant().toEpochMilli()
            val result=withContext(Dispatchers.IO) { nativeCalendar.provider.availability(selected,from,until,fields.start,fields.end,guard) }
            guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,calendarEditor=s.calendarEditor.copy(availability=result),
                notice="Availability is scoped ONLY to the selected device calendar and stated window, not other calendars/people or a reservation. An edit's original event may count as a conflict."))
        }
    }
    /** Only native UI calls this after the user selected a manually-created disposable record. */
    fun reviewCalendarSupport(id: String) {
        val old=current(id); if(!calendarEditable(old)) return
        val calendar=checkNotNull(old.calendarEditor.selected)
        val original=checkNotNull(old.calendarEditor.original) { "Select your manually created test event first" }
        invalidateNativeCalendar(id)
        val s=old.copy(revision=old.revision+1,calendarEditor=old.calendarEditor.copy(review=null,probeReview=null))
        val generation=GlobalTaskCancellation.generation; val guard=boundary(s,generation=generation)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.READING))
        launch(id,guard,"Support check not started. Select a past, timed, nonrecurring, zero-attendee event titled exactly UnoOne calendar test, with empty description/location and no reminders.") {
            val review=withContext(Dispatchers.IO) { qualification.prepare(CalendarCaller(id,s.threadId,s.revision,generation),calendar,original,guard) }
            guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.EXACT_REVIEW,calendarEditor=s.calendarEditor.copy(probeReview=review),notice="Review the bounded support check; no probe has run yet."))
        }
    }
    fun approveCalendarSupport(id: String, digest: String) {
        val s=current(id); val review=s.calendarEditor.probeReview ?: return
        if(s.kind!=WorkflowKind.LOCAL_CALENDAR_WRITE || s.busy || s.checkpoint!=WorkflowCheckpoint.EXACT_REVIEW) return
        val base=boundary(s,generation=review.base.caller.generation)
        val guard={ base(); check(current(id).calendarEditor.probeReview==review); require(review.digest==digest); NativeCalendarPolicy.requireCurrent(review.base,review.base.caller,review.base.digest,System.currentTimeMillis()) }
        guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.RESERVED,notice="Saving encrypted probe backup and workflow before dispatch. No automatic cleanup/retry."))
        launch(id,guard,"Probe outcome uncertain. Keep the known event and encrypted backup; inspect manually. Do not retry or overwrite concurrent edits.") {
            val result=withContext(Dispatchers.IO) { metadataWrites.withLock { qualification.run(review.base.caller,digest,guard) } }
            guard()
            val links=withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) }
            publishCalendarResult(s,result,links)
        }
    }
    fun newCalendarRequestAfterCheck(id: String) {
        val s=current(id); boundary(s)()
        require(s.checkpoint==WorkflowCheckpoint.SAVED_LOCALLY && !s.busy)
        begin(s.threadId,WorkflowKind.LOCAL_CALENDAR_WRITE,"New exact calendar request after support check")
    }
    fun reviewNativeCalendar(id: String, fields: CalendarFields) {
        val old=current(id); if(!calendarEditable(old)) return
        val selected=old.calendarEditor.selected ?: return
        val s=old.copy(revision=old.revision+1,calendarEditor=old.calendarEditor.copy(probeReview=null,review=null))
        val generation=GlobalTaskCancellation.generation; val guard=boundary(s,generation=generation)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.READING))
        launch(id,guard,"Review refused: grant both calendar permissions, verify exact times, or refresh/reselect a changed event. No event written.") {
            val review=withContext(Dispatchers.IO) { qualification.loadReceipt(guard); nativeCalendar.prepare(CalendarCaller(id,s.threadId,s.revision,generation),selected,fields,s.calendarEditor.original,guard) }
            guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.EXACT_REVIEW,calendarEditor=s.calendarEditor.copy(review=review),notice="Native exact review only. Separately approve once; no cloud-sync or invitation claim."))
        }
    }
    fun saveNativeCalendar(id: String, digest: String) {
        val s=current(id); val review=s.calendarEditor.review ?: return
        if(s.kind!=WorkflowKind.LOCAL_CALENDAR_WRITE || s.checkpoint!=WorkflowCheckpoint.EXACT_REVIEW || s.busy) return
        if(!calendarReadReady() || !calendarWriteReady()) {
            invalidateNativeCalendar(id)
            publishState(s.copy(revision=s.revision+1,checkpoint=WorkflowCheckpoint.NEEDS_PERMISSION,
                calendarEditor=s.calendarEditor.copy(probeReview=null,review=null),notice="Calendar permission missing before dispatch. No write started; grant the missing permission, Continue and prepare a fresh exact review."))
            return
        }
        val base=boundary(s,generation=review.caller.generation)
        val guard={ base(); check(current(id).calendarEditor.review==review); NativeCalendarPolicy.requireCurrent(review,CalendarCaller(id,s.threadId,current(id).revision,GlobalTaskCancellation.generation),digest,System.currentTimeMillis()) }
        guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.RESERVED,notice="Reserving encrypted operation before native write. Stop/crash may leave an uncertain result; never retry automatically."))
        launch(id,guard,"Save uncertain; inspect the persisted operation, never repeat.") {
            // Persist the owning conversation checkpoint before reservation/dispatch as well;
            // a fast process death must not strand an operation outside the restored thread UI.
            withContext(Dispatchers.IO) {
                metadataWrites.withLock {
                    WorkflowReservationStore.checkpoint(database,
                        ConversationWorkflowEntity(id,s.threadId,s.kind.name,s.revision,WorkflowCheckpoint.RESERVED.name,"","",System.currentTimeMillis()),guard)
                }
            }
            val result=withContext(Dispatchers.IO) { qualification.loadReceipt(guard); nativeCalendar.commit(review.caller,digest,guard) }
            guard()
            val links=withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) }
            publishCalendarResult(s,result,links)
        }
    }
    private fun publishCalendarResult(s: ConversationWorkflowState,result: NativeCalendarResult,links: List<WorkflowStepLinkEntity>) {
        val probeComplete=result is NativeCalendarResult.ProbeVerified || (result is NativeCalendarResult.ProbeInspection && result.qualifiedReceipt)
        val verified=result is NativeCalendarResult.NativeRecordVerified || probeComplete
        publishState(s.copy(checkpoint=if(verified) WorkflowCheckpoint.SAVED_LOCALLY else WorkflowCheckpoint.NEEDS_RECONCILIATION,
            calendarEditor=s.calendarEditor.copy(probeReview=null,review=null,result=result),receipts=links,
            notice=if(probeComplete) "Bounded support check receipt retained for this provider identity; not a universal atomicity guarantee. Start a new request and review every ordinary write separately." else if(result is NativeCalendarResult.ProbeInspection) "Read-only probe inspection only; original snapshot match does not prove rollback. Uncertainty retained; no new authority." else if(verified) "VerifiedSavedLocally: exact native record read back. Not cloud-sync verification, meeting booked, attendee delivery or invitation." else "Outcome uncertain. Inspect known returned record only. If no URI survived, manually inspect your calendar; no safe automatic retry."))
    }
    fun inspectNativeCalendar(id: String) {
        if(current(id).kind!=WorkflowKind.LOCAL_CALENDAR_WRITE || current(id).busy) return
        val s=inspectionState(id)
        suspended=false; val guard=boundary(s)
        launch(id,guard,"No verifiable native operation/record available. Keep uncertain; manually inspect the calendar, do not duplicate.") {
            val result=withContext(Dispatchers.IO) { nativeCalendar.reconcile(id,s.threadId,guard) }
            guard(); val links=withContext(Dispatchers.IO) { database.conversationWorkflowDao().links(id) }
            publishCalendarResult(s,result,links)
        }
    }

    fun readCalendar(id: String, date: String, zone: String, requestGeneration: Long = GlobalTaskCancellation.generation) {
        val s=current(id); if(s.busy || s.checkpoint in setOf(WorkflowCheckpoint.CONTINUE_REQUIRED,WorkflowCheckpoint.STOPPED,WorkflowCheckpoint.NEEDS_RECONCILIATION)) return
        if(ContextCompat.checkSelfPermission(context,Manifest.permission.READ_CALENDAR)!=PackageManager.PERMISSION_GRANTED) {
            publishState(s.copy(checkpoint=WorkflowCheckpoint.NEEDS_PERMISSION,notice="Calendar permission missing. Availability unknown; allow then Continue explicitly.")); return
        }
        val guard=boundary(s,generation=requestGeneration)
        publishState(s.copy(checkpoint=WorkflowCheckpoint.READING,calendarText=""))
        launch(id,guard,"Calendar unavailable/partial/invalid date. Availability unknown, never free or booked.") {
            val result=withContext(Dispatchers.IO) { CalendarNativeRead.read(context,date,zone,guard) }
            guard(); publishState(s.copy(checkpoint=WorkflowCheckpoint.NEEDS_CLARIFICATION,calendarText=result,notice="Read-only device calendar snapshot; no event created and not a free-time guarantee."))
        }
    }
    fun suspendSensitive() {
        if(suspended) return
        suspended=true
        if(nativeCalendarDelegate.isInitialized()) nativeCalendar.clear()
        if(qualificationDelegate.isInitialized()) qualification.clear()
        provider.stop(keepAuthorization=true)
        jobs.values.forEach { it.cancel() }; jobs.clear()
        _states.value.values.toList().forEach { s ->
            publishState(s.copy(revision=s.revision+1,sensitiveEpoch=s.sensitiveEpoch+1,userInstructions="",checkpoint=if(s.receipts.any { it.status=="NEEDS_RECONCILIATION" }) WorkflowCheckpoint.NEEDS_RECONCILIATION else ConversationPolicy.restored(s.checkpoint),source=null,draft=null,noteDraft=null,noteReview=null,identity=null,
                review=null,guardian=null,calendarEditor=CalendarEditorState(),inbox=null,calendarText="",reminderReview=null,
                notice="Private content and approvals cleared. Checkpoint retained. Explicit Continue/reselection required."))
        }
    }
    fun stopAll() {
        connectionBindings.clear()
        if(nativeCalendarDelegate.isInitialized()) nativeCalendar.clear()
        if(qualificationDelegate.isInitialized()) qualification.clear()
        provider.stop(); jobs.values.forEach { it.cancel() }; jobs.clear()
        _states.value.values.toList().forEach { s -> publishState(s.copy(revision=s.revision+1,sensitiveEpoch=s.sensitiveEpoch+1,userInstructions="",
            checkpoint=if(s.checkpoint in setOf(WorkflowCheckpoint.RESERVED,WorkflowCheckpoint.NEEDS_RECONCILIATION) || s.receipts.any { it.status=="NEEDS_RECONCILIATION" }) WorkflowCheckpoint.NEEDS_RECONCILIATION else if(s.kind==WorkflowKind.LOCAL_CALENDAR_WRITE && s.receipts.any { it.status in setOf("VERIFIED_SAVED_LOCALLY","PROBE_QUALIFIED") }) WorkflowCheckpoint.SAVED_LOCALLY else WorkflowCheckpoint.STOPPED,
            source=null,draft=null,noteDraft=null,noteReview=null,review=null,guardian=null,identity=null,calendarEditor=CalendarEditorState(),inbox=null,calendarText="",reminderReview=null,connectionNonce=null,
            notice="Stopped. Completed receipts remain; dispatched effects cannot be undone. No replay.")) }
    }
    fun close() { stopAll(); stopRegistration.close() }
}
