package com.unoone.agent.providers

import android.content.Context
import android.accounts.Account
import android.app.Activity
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.auth.api.identity.RevokeAccessRequest
import com.google.android.gms.common.api.Scope
import com.unoone.agent.vaultbridge.VaultConnection
import com.unoone.agent.personal.*
import kotlinx.serialization.json.JsonObject

/** Native UI only; never exposed to ActionExecutor, model tools, grants from JSON or sync. */
internal class ProviderService(context: Context,
    private val readApi: ((ProviderDispatchAuthority) -> GoogleHttpAdapter)? = null) {
    private val context=context.applicationContext
    internal class OAuthAttempt internal constructor(val ticket: ProviderDispatchAuthority,
        val vault: String, val epoch: Long, val started: Long, val scopes: Set<String>,
        val nonce: String = java.util.UUID.randomUUID().toString()) {
        internal var launcher: androidx.activity.result.ActivityResultLauncher<androidx.activity.result.IntentSenderRequest>? = null
        internal fun close() { ticket.close(); android.os.Handler(android.os.Looper.getMainLooper()).post { launcher?.unregister(); launcher=null } }
    }
    @Volatile private var pendingAttempt: OAuthAttempt? = null
    fun authorizationPending() = pendingAttempt != null
    private fun checkAttempt(attempt: OAuthAttempt) {
        check(pendingAttempt === attempt) { "Stale authorization attempt" }
        attempt.ticket.checkActive()
        check(VaultConnection.isBridgeAllowed() && attempt.vault==VaultConnection.localVaultId() && attempt.epoch==VaultConnection.sessionEpoch())
        check(android.os.SystemClock.elapsedRealtime()-attempt.started in 0..180_000)
    }
    private fun endAttempt(attempt: OAuthAttempt) { synchronized(this) { if(pendingAttempt===attempt) pendingAttempt=null }; attempt.close() }
    private val localGeneration = java.util.concurrent.atomic.AtomicLong()
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<ProviderDispatchAuthority>()
    private val reviews = java.util.concurrent.ConcurrentHashMap<String, ProviderDispatchAuthority>()
    private val boundChecks = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()
    private fun checkBound(review: Review) {
        if (review.source_binding != null) {
            review.source_binding.validate(review)
            checkNotNull(boundChecks[review.operation_id]) { "Source review no longer live; reselect and prepare again" }.invoke()
        }
    }
    /** Capture on the native gesture, BEFORE launching/queuing IO. Entry never renews it. */
    fun captureRequest(checkBinding: () -> Unit = {}): ProviderDispatchAuthority {
        val ticket = localGeneration.get()
        return ProviderDispatchAuthority { checkBinding(); ticket == localGeneration.get() }
    }
    fun stop(keepAuthorization: Boolean = false) {
        boundChecks.clear()
        localGeneration.incrementAndGet()
        active.forEach { it.close() }; active.clear()
        reviews.values.forEach { it.close() }; reviews.clear()
        if (!keepAuthorization) { pendingAttempt?.let(::endAttempt) }
    }
    private fun <T> network(ticket: ProviderDispatchAuthority, block: () -> T): T {
        active.add(ticket)
        return try { ticket.checkActive(); block() } finally { active.remove(ticket); ticket.close() }
    }
    /** Reconstruct consent from its original persisted manifest, reserve BEFORE transport,
     * and synchronously save the shared count. Adapter creation never grants/renews consent.
     */
    private fun reserveEgress(vault: String, epoch: Long, account: String, ticket: ProviderDispatchAuthority): (String, Long, Long) -> Unit { return { url, bytes, now ->
        ticket.checkActive()
        local { store, s ->
            // Acquiring the vault monitor may have waited behind storage IO after Stop.
            ticket.checkActive()
            check(s.vaultId == vault && VaultConnection.sessionEpoch() == epoch)
            val consent = checkNotNull(s.connectorConsent[account]) { "Fresh native Google consent required" }
            if (account == PROFILE_CONSENT) check(url == "https://gmail.googleapis.com/gmail/v1/users/me/profile")
            ProviderBudgetPolicy.reserve(s, consent, url, bytes, now)
            store.save(s)
        }
    } }
    private fun grantConsent(s: ProviderLocalState, account: String, write: Boolean, now: Long) {
        check(s.connectorConsent.size < 32 || account in s.connectorConsent) { "Consent capacity reached; retained without reset" }
        val previous = s.connectorConsent[account]
        s.connectorConsent[account] = ProviderConsentRecord(ProviderGuardian.googleManifest(account.takeUnless { it == PROFILE_CONSENT }, write, now), now,
            previous?.day ?: -1, previous?.requests ?: 0)
    }
    companion object {
        private const val PROFILE_CONSENT = "sdk-profile"
    }
    private fun <T> local(block: (ProviderStore,ProviderLocalState)->T): T = synchronized(VaultConnection) {
        check(VaultConnection.isBridgeAllowed()){ "The vault is closed. It opens with this phone's screen lock — open UnoOne on the unlocked phone, or see \"Local vault\"" }
        val epoch=VaultConnection.sessionEpoch();val id=checkNotNull(VaultConnection.localVaultId());val store=ProviderStore(context,id);val result=block(store,store.load());check(epoch==VaultConnection.sessionEpoch()){ "Vault session changed; reload/reconcile" };result
    }
    fun view(): ProviderView = local {_,s->ProviderView(if(s.config==null)"UNCONFIGURED" else if(s.tokens==null)"DISCONNECTED" else "CONNECTED_NOT_QUALIFIED",s.tokens?.account,s.config!=null,s.entries.toList(),s.discarded.toList())}
    fun connectedStatus(): ConnectedAppState = try { local { _, s ->
        ConnectedAppsPolicy.google(s.config != null, false, s.tokens?.account, s.tokens?.scopes.orEmpty(),
            s.tokens?.expiresMs, System.currentTimeMillis(), s.lastReadMs, s.lastReadOperation, s.observedAccessError)
    } } catch (_: Exception) { ConnectedAppsPolicy.google(false, true, null, emptySet(), null, System.currentTimeMillis(), null, "", "") }
    /** User-controlled erasure, only reviews proven never reserved. All attempted/terminal
     * evidence stays intact; dropping a draft cannot mint a grant or make a receipt replayable. */
    fun discardUnattempted(): Int = local { store,s ->
        val ids=s.entries.filter(ProviderRetention::unattempted).map { it.review.operation_id }.toSet()
        ids.forEach { reviews.remove(it)?.close(); boundChecks.remove(it) }
        val removed=ProviderRetention.discardUnattempted(s)
        store.save(s); removed
    }
    fun configure(clientId: String) = local {store,s->check(s.tokens==null){"Disconnect first"};val config=AndroidOAuthConfig(clientId);config.validate();s.config=config;store.save(s)}
    /** Google does not support desktop loopback/custom-scheme OAuth on Android.
     * Official SDK launches a Google-owned resolution PendingIntent. Its registered
     * package/signer determines Android client, not a web/server/desktop client ID. */
    fun authorize(activity: Activity, write: Boolean, onResult: (OAuthAttempt, AuthorizationResult)->Unit, onError: (String)->Unit) {
        var created: OAuthAttempt? = null
        try {
            val host=activity as? androidx.activity.ComponentActivity ?: error("Activity result registry required")
            val scopes=(READ_SCOPES + if(write)listOf("https://www.googleapis.com/auth/gmail.compose","https://www.googleapis.com/auth/gmail.modify","https://www.googleapis.com/auth/calendar.events") else emptyList()).toSet()
            val attempt=local { _,s ->
                checkNotNull(s.config){"UNCONFIGURED"}.validate()
                synchronized(this) {
                    check(pendingAttempt==null) { "Authorization already pending; cancel it before reconnecting" }
                    OAuthAttempt(ProviderDispatchAuthority(),s.vaultId,VaultConnection.sessionEpoch(),android.os.SystemClock.elapsedRealtime(),scopes)
                        .also { pendingAttempt=it; created=it }
                }
            }
            fun failure(message: String) {
                // A late A callback must neither clear B nor display a result as B's.
                if(pendingAttempt===attempt) { endAttempt(attempt); onError(message) }
            }
            val route=OAuthCallbackRoute<AuthorizationResult>({ checkAttempt(attempt) }) { onResult(attempt,it) }
            attempt.launcher=registerOAuthResolution(host.activityResultRegistry,attempt.nonce,
                { checkAttempt(attempt) },{ Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(it) },
                route::result,{ failure("Invalid, denied or stale authorization return; reconnect explicitly.") })
            val request=AuthorizationRequest.builder().setRequestedScopes(scopes.map(::Scope)).build()
            Identity.getAuthorizationClient(activity).authorize(request).addOnSuccessListener { result ->
                try {
                    checkAttempt(attempt)
                    if(result.hasResolution()) {
                        val resolution=checkNotNull(result.pendingIntent)
                        checkAttempt(attempt)
                        route.resolution { checkNotNull(attempt.launcher).launch(androidx.activity.result.IntentSenderRequest.Builder(resolution.intentSender).build()) }
                    } else route.result(result)
                } catch(_:Exception) { failure("Authorization stale or unavailable; no connection.") }
            }.addOnFailureListener { failure("Google authorization unavailable or declined. Check registered package/signer and Play services.") }
        } catch(_:Exception) {
            created?.let(::endAttempt)
            onError("Authorization unavailable, already pending or locked: configure registered Android client first")
        }
    }
    fun accept(attempt: OAuthAttempt, result: AuthorizationResult) {
        try {
            checkAttempt(attempt)
            val ticket=attempt.ticket
            val access=checkNotNull(result.accessToken); require(access.isNotEmpty() && access.length<=8192)
            val granted=result.grantedScopes.toSet()
            require(READ_SCOPES.all { it in granted }) { "Required read scopes not granted" }
            // Incremental Google grants may include older privileges. Never install any outside
            // this gesture's policy; explicit wider reconnect is required instead.
            require(granted.all { it in attempt.scopes }) { "Returned scopes exceed this exact request" }
            ticket.bindCheck { checkAttemptIdentity(attempt) }
            local { store,s -> checkAttempt(attempt); grantConsent(s,PROFILE_CONSENT,false,System.currentTimeMillis()); store.save(s) }
            network(ticket) {
                val account=GoogleHttpAdapter(access,"",granted,authority=ticket,
                    egressAuthorization=reserveEgress(attempt.vault,attempt.epoch,PROFILE_CONSENT,ticket)).profile()
                local { store,s ->
                    checkAttempt(attempt)
                    require(s.tokens==null || s.tokens?.account==account) { "Account changed; disconnect old account first" }
                    s.tokens=ProviderTokens(access,account,granted,System.currentTimeMillis()+45*60*1000)
                    grantConsent(s,account,granted.any { it !in READ_SCOPES },System.currentTimeMillis())
                    s.observedAccessError=""; checkAttempt(attempt); store.save(s)
                }
            }
        } finally { endAttempt(attempt) }
    }
    // Nonrecursive identity check used by the ticket itself on every network queue boundary.
    private fun checkAttemptIdentity(attempt: OAuthAttempt) {
        check(pendingAttempt===attempt && VaultConnection.isBridgeAllowed() && attempt.vault==VaultConnection.localVaultId() && attempt.epoch==VaultConnection.sessionEpoch())
        check(android.os.SystemClock.elapsedRealtime()-attempt.started in 0..180_000)
    }
    fun disconnect(onRemoteResult: (String)->Unit) {
        stop()
        val old=local {store,s->val old=s.tokens;s.tokens=null;s.lastReadMs=null;s.lastReadOperation="";s.observedAccessError="";s.connectorConsent.clear();ProviderRetention.disconnect(s);store.save(s);old}
        if(old==null){onRemoteResult("Local access revoked");return}
        val request=RevokeAccessRequest.builder().setAccount(Account(old.account,"com.google")).setScopes(old.scopes.map(::Scope)).build()
        Identity.getAuthorizationClient(context).revokeAccess(request).addOnSuccessListener {onRemoteResult("Local and Google access revoked")}.addOnFailureListener {onRemoteResult("Local access revoked; remote revocation unconfirmed. Remove app access in Google Account settings.")}
    }
    private fun api(s: ProviderLocalState, ticket: ProviderDispatchAuthority): GoogleHttpAdapter {
        ticket.checkActive()
        val token = checkNotNull(s.tokens) { "Connect Google first" }
        check(System.currentTimeMillis() < token.expiresMs) { "Token expired; reconnect through Google SDK" }
        return GoogleHttpAdapter(token.access, token.account, token.scopes, authority = ticket,
            egressAuthorization = reserveEgress(s.vaultId, VaultConnection.sessionEpoch(), token.account, ticket))
    }
    fun read(ticket: ProviderDispatchAuthority, operation: String,container: String="",query: String="",id: String="",start: String="",end: String="",page: String?=null, limit: Int=50, expectedAccount: String?=null): JsonObject {
        return network(ticket) {
            val api = readApi?.invoke(ticket) ?: local { _, s -> api(s, ticket) }
            require(expectedAccount == null || api.account == expectedAccount) { "Selected Google account changed" }
            try {
                val result = when(operation) { "SEARCH" -> api.search(container,query,page,limit); "MESSAGE" -> api.message(container,id); "THREAD" -> api.thread(container,id); "LABELS" -> api.labels(); "CALENDARS" -> api.calendars(page); "EVENTS" -> api.events(container,start,end,page); "FREE_BUSY" -> api.freeBusy(container,start,end); else -> error("Unsupported read") }
                ticket.checkActive()
                if (readApi == null) local { store, s -> ticket.checkActive(); s.lastReadMs=System.currentTimeMillis(); s.lastReadOperation=operation; s.observedAccessError=""; store.save(s) }
                result
            } catch (e: ProviderHttpFailure) {
                if (readApi == null) local { store, s -> ticket.checkActive(); s.observedAccessError=if(e.code==401) "EXPIRED_OR_REVOKED" else if(e.code==403) "DENIED" else "REQUEST_FAILED"; store.save(s) }
                throw e
            } catch (e: ProviderTransportFailure) {
                if (readApi == null) local { store, s -> ticket.checkActive(); s.observedAccessError="TRANSPORT_UNAVAILABLE"; store.save(s) }
                throw e
            }
        }
    }
    /** One list + at most five individual reads. Each child still enters read(), native
     * scope/account checks, persisted consent/budget and actual Google HTTPS transport.
     * Never pages or retries. The root was captured on the gesture, not inside this queue. */
    fun readInbox(ticket: ProviderDispatchAuthority, account: String): ProviderMailContent.Inbox = network(ticket) {
        ticket.checkActive()
        val listing = read(ticket.child(), "SEARCH", "INBOX", limit=5, expectedAccount=account)
        val ids = ProviderMailContent.inboxIds(listing)
        val rows = ids.map { id ->
            ticket.checkActive()
            try {
                val message = read(ticket.child(), "MESSAGE", "INBOX", id=id, expectedAccount=account)
                ticket.checkActive()
                val source = com.unoone.agent.conversation.ConversationPolicy.boundedSource(ProviderMailContent.selected(account,"INBOX",message))
                require(source.id == id && source.body.isNotBlank())
                ProviderMailContent.InboxRow(id, source, "")
            } catch (e: Exception) {
                ticket.checkActive() // Stop/session/account changes must not become a partial success.
                if(e is kotlinx.coroutines.CancellationException) throw e
                if(e is ProviderHttpFailure && e.code in setOf(401,403)) throw e
                ProviderMailContent.InboxRow(id, null, "Message unavailable or unsupported. No content inferred; select a readable message or explicitly refresh.")
            }
        }
        ticket.checkActive()
        ProviderMailContent.Inbox(account, rows, listing["nextPageToken"] != null, System.currentTimeMillis())
    }
    private fun note(review: Review,detail: String) {
        val service=PersonalAgentService(context);val v=service.view();val task=v.tasks.firstOrNull{it.spec.task_id==review.task_id && !it.deleted}?:error("Choose an existing task")
        require(v.conflicts.isEmpty() && review.owner_replica==v.replicaId && (task.ownerReplicaId==null || task.ownerReplicaId==v.replicaId) && task.status!="CANCELLED"){"Conflicted/cancelled/foreign task owner; held"}
        if(detail.startsWith("NEEDS_RECONCILIATION"))require(task.draft.contains(review.operation_id) && task.draft.contains(review.digest())){"Task changed after preparation; fresh review required"}
        service.mutate(PersonalRequest(PersonalLedger.id(),v.revision,PersonalAction.EDIT,review.task_id,task.spec.goal,"Provider ${review.operation_id} · ${review.account} · ${review.container} · ${review.digest()}\n$detail\nDeclarative note, not execution authority. Exact review remains device-local.",null,v.replicaId))
    }
    fun prepare(review: Review) = local {store,s->
        require(review.source_binding == null) { "Use native source-bound preparation" }
        review.validate(System.currentTimeMillis());require(s.discarded.none { it.operationId==review.operation_id });require(s.entries.size<128 && s.entries.none{it.review.operation_id==review.operation_id || (it.review.task_id==review.task_id && it.status==CommitStatus.NEEDS_RECONCILIATION)}){"Uncertain existing task attempt must reconcile before preparing again"};require(s.tokens==null || s.tokens?.account==review.account)
        note(review,"PREPARED locally; no external effect")
        s.entries.add(PreparedEntry(review,review.digest()));store.save(s)
    }
    /** Explicit encrypted-local retention of exact review. Never writes email to shared ledger. */
    fun prepareBound(ticket: ProviderDispatchAuthority, review: Review, checkActive: () -> Unit) = local { store, s ->
        ticket.checkActive(); checkActive(); checkNotNull(review.source_binding).validate(review)
        review.validate(System.currentTimeMillis())
        require(s.discarded.none { it.operationId==review.operation_id }) { "Discarded review cannot replay" }
        require(s.tokens?.account == review.account)
        require(s.entries.size < 128 && s.entries.none { it.review.operation_id == review.operation_id ||
            (it.review.task_id == review.task_id && it.status == CommitStatus.NEEDS_RECONCILIATION) }) { "Uncertain attempt must reconcile first" }
        boundChecks[review.operation_id] = checkActive
        checkBound(review); ticket.checkActive()
        s.entries.add(PreparedEntry(review, review.digest())); store.save(s)
        checkBound(review); ticket.checkActive()
    }
    /** §3.6 guardian decision shown BEFORE commit; no effect. */
    fun guardianPreview(ticket: ProviderDispatchAuthority, operationId: String): com.unoone.agent.core.guardian.Decision? = local { _, s ->
        ticket.checkActive()
        val entry = s.entries.single { it.review.operation_id == operationId }
        check(entry.status == CommitStatus.PREPARED)
        checkBound(entry.review)
        if(entry.review.source_binding != null) ticket.bindCheck { checkBound(entry.review) }
        reviews.put(operationId, ticket)?.close()
        ProviderGuardian.decision(entry.review, ProviderGuardian.context(s))
    }
    fun consentPreview(write: Boolean): String = ProviderGuardian.googleManifest(null,write,System.currentTimeMillis()).consentPreview()
    /** Visible report/correct-warning control: records a correction note on the task through the runtime's tiny API. */
    fun guardianCorrection(taskId: String,fingerprint: String,kind: com.unoone.agent.core.guardian.CorrectionKind,comment: String) {
        require(fingerprint.length<=2048 && comment.length<=2048)
        PersonalAgentService(context).withStore {store->store.save(store.load().recordGuardianNote(taskId,com.unoone.agent.core.guardian.Correction.create(kind,fingerprint,comment,System.currentTimeMillis()).ledgerNote(),System.currentTimeMillis()))}
    }
    fun commit(operationId: String, exactDigest: String, acknowledgedFingerprint: String? = null): ProviderReceipt {
        val ticket = checkNotNull(reviews.remove(operationId)) { "Open a fresh native review before confirming" }
        return network(ticket) {
            // Reserve under the local store lock, but NEVER hold the vault monitor over HTTP.
            val reserved = local { store, s ->
                ticket.checkActive()
                val entry = s.entries.single { it.review.operation_id == operationId }
                check(entry.status == CommitStatus.PREPARED) { "Already attempted; reconcile, never replay" }
                checkBound(entry.review)
                val api = api(s, ticket)
                val grant = CapabilityGrant.fromNativeReview(entry.review, exactDigest, System.currentTimeMillis())
                grant.check(entry.review, api.account, System.currentTimeMillis())
                val ctx = ProviderGuardian.context(s)
                val guardianReceipt = try { ProviderGuardian.enforce(entry.review, ctx, acknowledgedFingerprint, System.currentTimeMillis()) } catch (refusal: com.unoone.agent.core.guardian.GuardianRefusal) {
                    if(entry.review.source_binding == null) runCatching { PersonalAgentService(context).withStore { ps -> ps.save(ps.load().recordGuardianNote(entry.review.task_id, refusal.receipt.ledgerNote(), System.currentTimeMillis())) } }
                    throw refusal
                }
                entry.status = CommitStatus.NEEDS_RECONCILIATION
                store.save(s) // reservation survives Stop, timeout, lock and process death
                if (entry.review.source_binding == null) note(entry.review, "NEEDS_RECONCILIATION: attempt reserved; automatic retries forbidden")
                if(entry.review.source_binding == null) guardianReceipt?.let { r -> PersonalAgentService(context).withStore { ps -> ps.save(ps.load().recordGuardianNote(entry.review.task_id, r.ledgerNote(), System.currentTimeMillis())) } }
                Reserved(entry.review, api.withGuardian(ctx, acknowledgedFingerprint), grant, s.vaultId, VaultConnection.sessionEpoch())
            }
            val receipt = try { reserved.api.commit(reserved.review, reserved.grant) }
                catch(_:ProviderPreflightRefusal) { ProviderReceipt(reserved.review.operation_id,reserved.review.task_id,reserved.review.account,"",reserved.review.container,CommitStatus.REJECTED,System.currentTimeMillis(),"REJECTED_NO_DISPATCH: selected incoming source preflight failed. No automatic replay; start a new workflow and review explicitly.") }
            // A Stop after dispatch/readback keeps the durable reservation uncertain; no optimistic
            // success is written into a different session and no interruption authorizes replay.
            ticket.checkActive()
            local { store, s ->
                check(s.vaultId == reserved.vault && VaultConnection.sessionEpoch() == reserved.epoch)
                val entry = s.entries.single { it.review.operation_id == operationId }
                check(entry.status == CommitStatus.NEEDS_RECONCILIATION)
                entry.receipt = receipt; entry.status = receipt.status; store.save(s)
                if (entry.review.source_binding == null) note(entry.review, "Provider outcome ${receipt.status}: ${receipt.provider_id}. Task remains review-only.")
            }
            receipt
        }
    }
    private data class Reserved(val review: Review, val api: GoogleHttpAdapter, val grant: CapabilityGrant, val vault: String, val epoch: Long)
    fun reconcile(ticket: ProviderDispatchAuthority, operationId: String, providerId: String): ProviderReceipt {
        return network(ticket) {
            val reserved = local { _, s ->
                val entry = s.entries.single { it.review.operation_id == operationId }
                check(entry.status == CommitStatus.NEEDS_RECONCILIATION)
                Triple(entry.review, api(s, ticket), s.vaultId to VaultConnection.sessionEpoch())
            }
            val receipt = reserved.second.verify(reserved.first, providerId)
            ticket.checkActive()
            local { store, s ->
                check(s.vaultId == reserved.third.first && VaultConnection.sessionEpoch() == reserved.third.second)
                val entry = s.entries.single { it.review.operation_id == operationId }
                check(entry.status == CommitStatus.NEEDS_RECONCILIATION)
                entry.receipt = receipt; entry.status = receipt.status; store.save(s)
                if (entry.review.source_binding == null) note(entry.review, "Provider reconciliation VERIFIED: ${receipt.provider_id}; no resend occurred")
            }
            receipt
        }
    }
}
