package com.unoone.agent.peersync

import android.content.Context
import com.unoone.agent.personal.PersonalLedger
import com.unoone.agent.personal.PersonalStore
import com.unoone.agent.personal.PersonalView
import com.unoone.agent.vault.VaultRecordReader
import com.unoone.agent.vault.VaultRecordWriter
import com.unoone.agent.vaultbridge.VaultConnection
import java.io.File
import java.net.Socket
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import com.unoone.agent.privacy.OfflineOnly
import kotlinx.serialization.encodeToString

/** Explicit foreground/unlocked transactions only. Authoritative outbound data stays in
 * PersonalStore; this encrypted store holds pins, selection, inbound history and cursors. */
class PeerSyncService(context: Context) {
    companion object { const val RECORD_ID = "98e180e1-d876-44c7-b069-e83e6b703070" }
    private val root = File(context.applicationContext.noBackupFilesDir.canonicalFile, "local-file-vault")
    private val app = context.applicationContext
    private val boundary = PeerCommitBoundary()
    val lastStopOutcome: String get() = boundary.lastStopOutcome
    @Volatile private var socket: Socket? = null
    internal data class View(val state: PeerState, val local: PersonalView, val counts: PeerCounts,
        val ticket: PeerTicket, val receipt: String = "")
    internal fun ticket() = PeerTicket(boundary.ticket(), VaultConnection.sessionEpoch())
    private fun current(t: PeerTicket, network: Boolean) = t.valid(boundary.ticket(), VaultConnection.sessionEpoch(),
        VaultConnection.isBridgeAllowed(), network && runCatching { OfflineOnly.isOn(app) }.getOrDefault(true))
    private data class Session(val vault: String, val epoch: Long, val reader: VaultRecordReader, val writer: VaultRecordWriter, val ledger: PersonalLedger, val state: PeerState)
    fun stop() {
        val old = synchronized(boundary) { boundary.stop(); socket.also { socket = null } }
        runCatching { old?.close() }
    }
    private fun exists(id: String): Boolean {
        val f = File(root, "VAULT/records/$id.enc.json"); var a: File? = f
        while (a != null) { require(!Files.isSymbolicLink(a.toPath())); a = a.parentFile }
        require(f.canonicalFile == f.absoluteFile)
        return try { val meta = Files.readAttributes(f.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS); require(meta.isRegularFile && meta.size() <= 10 * 1024 * 1024); true }
        catch (_: NoSuchFileException) { false }
    }
    private fun session(): Session {
        check(VaultConnection.isBridgeAllowed()) { "The vault is closed. It opens with this phone's screen lock — open UnoOne on the unlocked phone, or see \"Local vault\"" }
        val vault = checkNotNull(VaultConnection.localVaultId()); val reader = checkNotNull(VaultConnection.reader()); val writer = checkNotNull(VaultConnection.writer())
        val ledger = PersonalStore(vault, reader, writer) { exists(PersonalLedger.RECORD_ID) }.load()
        val state = if (!exists(RECORD_ID)) {
            val alias = "unoone-peer-$vault-v1" // failed first save leaves a detectable orphan; never silently rotate
            val v = ledger.view(); val fp = NativePeerHttps.generate(alias)
            PeerState(1, vault, PeerOffer(1, ledger.replica_id, v.agent.person_id, v.agent.agent_id, fp), alias).also { save(writer, it) }
        } else {
            val (meta, bytes) = reader.readRecord(RECORD_ID)
            try { require(meta["tombstone"] != true); val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString(); PeerProtocol.preflight(text, PeerProtocol.MAX_STORE); PeerProtocol.json.decodeFromString<PeerState>(text) }
            finally { bytes.fill(0) }
        }
        require(state.version == 1 && state.vault_id == vault && state.local.replica_id == ledger.replica_id && (state.local.person_id == ledger.view().agent.person_id || ledger.shared != null))
        state.local.validate(); require(state.received.size <= 2048); state.remoteTasks()
        require(NativePeerHttps.fingerprint(state.key_alias) == state.local.fingerprint) { "Pairing key lost or changed; no silent trust reset" }
        return Session(vault, VaultConnection.sessionEpoch(), reader, writer, ledger, state)
    }
    private fun save(writer: VaultRecordWriter, state: PeerState) {
        val bytes = PeerProtocol.json.encodeToString(state).toByteArray(); require(bytes.size <= PeerProtocol.MAX_STORE) { "Review store full; nothing evicted" }
        val now = Instant.now().toString()
        val metadata = mapOf<String, Any?>("record_id" to RECORD_ID, "record_type" to "CONTEXT_SNAPSHOT", "schema_version" to 1, "encryption_version" to 1,
            "created_at" to now, "updated_at" to now, "revision" to 1, "origin_platform" to "peer-local", "origin_device_id" to "local", "transaction_id" to PersonalLedger.id(),
            "content_hash" to "", "parent_record_id" to null, "source_record_ids" to emptyList<String>(), "privacy_level" to "PRIVATE", "tombstone" to false, "deleted_at" to null)
        try { writer.writeRecord(metadata, bytes) } finally { bytes.fill(0) }
    }
    private fun snapshot(t: PeerTicket, state: PeerState, ledger: PersonalLedger) =
        View(state, ledger.view(), PeerCounts.read(state, ledger), t)

    // Ticket is captured on the screen, not when a queued IO job eventually starts.
    private fun checked(t: PeerTicket, expected: View? = null, network: Boolean = false): Session {
        check(current(t, network)) { "Session changed or transfer disabled" }
        val s = session()
        check(s.epoch == t.epoch && current(t, network))
        if (expected != null) {
            check(expected.ticket == t && s.state == expected.state && s.ledger.view() == expected.local) {
                "Pairing or board changed. Reopen details and review again."
            }
        }
        return s
    }
    internal fun view(t: PeerTicket): View = boundary.commit(t.generation) { synchronized(VaultConnection) {
        val s = checked(t); snapshot(t, s.state, s.ledger)
    } }
    internal fun approve(shown: View, offer: String, selection: PeerSelection, choice: IdentityChoice,
                         compared: Boolean, archive: Boolean): View = update(shown) { s ->
        require(choice != IdentityChoice.UNIFY_ARCHIVE || archive)
        s.state.approve(PeerProtocol.parseOffer(offer), selection, choice, compared, s.ledger)
    }
    internal fun revoke(shown: View): View = update(shown) { s ->
        s.state.copy(peer = s.state.active().copy(revoked = true))
    }
    private fun update(shown: View, change: (Session) -> PeerState): View =
        boundary.commit(shown.ticket.generation, persistence = true) { synchronized(VaultConnection) {
            val s = checked(shown.ticket, shown); val next = change(s)
            val result = snapshot(shown.ticket, next, s.ledger)
            check(current(shown.ticket, false)); save(s.writer, next); result
        } }

    internal class Interrupted(val progress: String, cause: Exception) : Exception(progress, cause)
    internal fun sync(shown: View, address: String, limit: Int): View {
        val run = PeerRun(shown.counts, limit)
        var last = shown
        try {
            while (true) {
                val (saved, empty) = exchangeOne(last, address)
                last = saved
                if (!run.recorded(last.counts, empty)) break
            }
            return last.copy(receipt = "${run.summary} ${run.reason}")
        } catch (e: Exception) {
            val hint = if (runCatching { OfflineOnly.isOn(app) }.getOrDefault(true)) "Offline only blocks peer sync."
                else "Check the address, both approvals, vault and Power listener."
            throw Interrupted("${run.summary} $hint The last attempt is unverified. Reopen details; use Listen and Sync one page to resume from saved cursors.", e)
        }
    }
    private fun exchangeOne(shown: View, address: String): Pair<View, Boolean> {
        val t = shown.ticket
        fun allowed() = current(t, true)
        val s = boundary.commit(t.generation) { synchronized(VaultConnection) { checked(t, shown, true) } }
        val page = s.state.page(s.ledger, s.state.sent_ack)
        val cursor = s.state.received.size.toLong()
        val reply = NativePeerHttps.exchange(address, s.state, PeerExchange(page, cursor), ::allowed) { connection ->
            if (connection == null) synchronized(boundary) { if (boundary.isCurrent(t.generation)) socket = null }
            else try { boundary.commit(t.generation) { check(allowed()); socket = connection } }
            catch (error: Exception) { runCatching { connection.close() }; throw error }
        }
        return boundary.commit(t.generation, persistence = true) { synchronized(VaultConnection) {
            val live = checked(t, shown, true)
            require(reply.acknowledged in live.state.sent_ack..(page.changes.lastOrNull()?.sequence ?: page.after)) { "Invalid peer ACK" }
            val next = live.state.receive(reply.page).copy(sent_ack = reply.acknowledged)
            val merged = next.mergeInto(live.ledger)
            val result = snapshot(t, next, merged)
            check(allowed())
            PersonalStore(live.vault, live.reader, live.writer) { exists(PersonalLedger.RECORD_ID) }.save(merged)
            save(live.writer, next) // A failed cursor save is repaired by idempotent replay.
            result to (reply.page.after == cursor && reply.page.changes.isEmpty())
        } }
    }
}

/** Defines the winning boundary, rather than pretending a final check eliminates a TOCTOU race.
 * A partial two-store write can still fail; existing idempotent receive/merge permits reconciliation.
 */
internal class PeerCommitBoundary {
    private var generation = 0L
    private var committed = -1L
    private var uncertain = -1L
    @Volatile var lastStopOutcome = "Stopped before local commit"
        private set
    @Synchronized fun ticket(): Long = generation
    @Synchronized fun isCurrent(ticket: Long): Boolean = ticket == generation
    @Synchronized fun stop() {
        lastStopOutcome = if (uncertain == generation) "Stopped; verify possible partial persistence" else if (committed == generation) "Local commit already completed before Stop" else "Stopped; any partial persistence needs reconciliation"
        generation++
    }
    @Synchronized fun <T> commit(ticket: Long, persistence: Boolean = false, block: () -> T): T {
        check(ticket == generation) { "Peer session stopped before local commit" }
        if (persistence) uncertain = generation
        val result = block()
        if (persistence) { committed = generation; uncertain = -1L }
        return result
    }
}
