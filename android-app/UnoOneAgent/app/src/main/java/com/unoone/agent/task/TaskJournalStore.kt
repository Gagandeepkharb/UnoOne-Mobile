package com.unoone.agent.task

import android.content.Context
import android.util.AtomicFile
import com.unoone.agent.core.task.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.concurrent.atomic.AtomicLong

/** Metadata only; noBackupFilesDir excludes this journal from Android backup/transfer. */
class TaskJournalStore internal constructor(private val file: AtomicFile,
    private val afterCommit: () -> Unit = {}) {
    constructor(context: Context) : this(AtomicFile(File(context.noBackupFilesDir, "native-task-journal.json")))
    private var epoch: String? = null
    private val shared = synchronized(diskLock) {
        states.getOrPut(file.baseFile.canonicalPath) { SharedState() }
    }
    var health: String
        get() = shared.health
        private set(value) { shared.health = value }
    /** Bounded diagnostic: exception type and journal frame only, never exception messages or payloads. */
    val failureCause: String? get() = shared.failureCause
    private fun failed(phase: String, error: Exception) {
        val frame = error.stackTrace.firstOrNull { it.className == TaskJournalStore::class.java.name }
        shared.failureCause = (phase + "/" + error.javaClass.simpleName + "/" + (frame?.methodName ?: "unknown") + ":" + (frame?.lineNumber ?: 0)).take(160)
        health = phase
    }
    companion object {
        private val diskLock = Any()
        private class SharedState {
            @Volatile var health = "HEALTHY"
            @Volatile var failureCause: String? = null
        }
        private val states = mutableMapOf<String, SharedState>()
        /** All constructors share serialization, failure state and on-disk sequence allocation. */
        fun shared(context: Context): TaskJournalStore = TaskJournalStore(context.applicationContext)
        const val MAX_BYTES = 524288
        const val MAX_ROWS = 512
        /** Terminal states; only wholly reconciled histories are eligible for compaction. */
        private val terminalStates = setOf("SUCCEEDED", "ACTION_VERIFIED", "UNVERIFIED", "NEEDS_USER", "FAILED", "CANCELLED")
        private val token = Regex("[A-Za-z0-9_.:-]{1,128}")
        private fun checksum(row: JSONObject): String {
            val canonical = row.keys().asSequence().filter { it != "checksum" }.sorted()
                .joinToString("\n") { key -> key + "=" + JSONObject.quote(row.get(key).toString()) }
            return java.security.MessageDigest.getInstance("SHA-256")
                .digest(canonical.toByteArray(Charsets.UTF_8)).toHexString()
        }
        internal fun strictRow(row: JSONObject, previousSequence: Long): JSONObject {
            if (row.has("fence")) {
                require(row.keys().asSequence().toSet() == setOf("version", "sequence", "id", "workflow", "operation", "step", "fence", "assurance", "checksum"))
                require(row.get("version") is Number && row.getLong("version") == 3L)
                require(row.get("sequence") is Number && row.getLong("sequence") > previousSequence && row.getLong("sequence") < Long.MAX_VALUE)
                require(row.get("step") is Number && row.getInt("step") in 0..39)
                listOf("id", "workflow", "operation").forEach { key ->
                    require(row.get(key) is String && java.util.UUID.fromString(row.getString(key)).toString() == row.getString(key))
                }
                require(row.getString("fence") in setOf("INTENT_COMMITTED", "PAGE_OBSERVED", "RETRY_REVIEWED"))
                require(row.getString("assurance") == when (row.getString("fence")) {
                    "PAGE_OBSERVED" -> "PAGE_OBSERVED"
                    "RETRY_REVIEWED" -> "USER_REPORTED"
                    else -> "NONE"
                })
                require(row.getString("checksum") == checksum(row))
                return row
            }
            val summary = row.has("state")
            val required = if (summary) setOf("version", "sequence", "id", "state", "source", "role", "priority", "checksum")
                else setOf("version", "sequence", "id", "stage", "step", "checksum")
            val allowed = required + if (summary) setOf("parent", "outcome") else setOf("capability", "producer")
            val keys = row.keys().asSequence().toSet()
            require(keys.containsAll(required) && allowed.containsAll(keys))
            fun string(key: String): String { val v = row.get(key); require(v is String); return v }
            fun number(key: String): Long { val v = row.get(key); require(v is Long || v is Int); return (v as Number).toLong() }
            require(number("version") == 2L)
            require(number("sequence") > previousSequence && number("sequence") < Long.MAX_VALUE)
            require(token.matches(string("id")))
            if (summary) {
                val state = TaskState.valueOf(string("state"))
                TaskSource.valueOf(string("source")); TaskPriority.valueOf(string("priority"))
                require(string("role").length <= 80 && token.matches(string("role")))
                if (row.has("parent")) require(token.matches(string("parent")))
                val outcome = if (row.has("outcome")) TaskOutcome.valueOf(string("outcome")) else null
                val valid = when (state) {
                    TaskState.SUCCEEDED -> outcome in setOf(TaskOutcome.VERIFIED, TaskOutcome.RESPONDED)
                    TaskState.ACTION_VERIFIED -> outcome == TaskOutcome.ACTION_VERIFIED
                    TaskState.UNVERIFIED -> outcome == TaskOutcome.UNVERIFIED
                    TaskState.NEEDS_USER -> outcome == TaskOutcome.NEEDS_USER
                    TaskState.FAILED -> outcome == TaskOutcome.FAILED
                    TaskState.CANCELLED -> outcome == TaskOutcome.CANCELLED
                    else -> outcome == null
                }
                require(valid)
            } else {
                ReceiptStage.valueOf(string("stage")); require(number("step") >= 0)
                if (row.has("capability")) TaskCapability.valueOf(string("capability"))
                if (row.has("producer")) {
                    require(TaskSource.valueOf(string("producer")) in setOf(TaskSource.BROWSER, TaskSource.SKILL))
                    require(string("stage") == ReceiptStage.DISPATCH_INTENT.name)
                    require(string("capability") == TaskCapability.UI_WRITE.name)
                }
            }
            require(string("checksum") == checksum(row))
            return row
        }
        /** Closed scalar-only schema; reject row 513 before allocating its contents. */
        internal fun decode(bytes: ByteArray): List<JSONObject> = decodeSnapshot(bytes).second
        private fun decodeSnapshot(bytes: ByteArray): Pair<String?, List<JSONObject>> {
            require(bytes.size <= MAX_BYTES)
            val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            val text = decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
            val reader = android.util.JsonReader(java.io.StringReader(text))
            reader.isLenient = false
            val rows = ArrayList<JSONObject>()
            var epoch: String? = null
            reader.use {
                if (it.peek() == android.util.JsonToken.BEGIN_OBJECT) {
                    it.beginObject()
                    require(it.nextName() == "epoch")
                    epoch = it.nextString().also { value -> require(java.util.UUID.fromString(value).toString() == value) }
                    require(it.nextName() == "rows")
                }
                it.beginArray()
                var sequence = 0L
                while (it.hasNext()) {
                    require(rows.size < MAX_ROWS)
                    val row = JSONObject()
                    it.beginObject()
                    while (it.hasNext()) {
                        val key = it.nextName()
                        require(!row.has(key) && row.length() < 12)
                        when (it.peek()) {
                            android.util.JsonToken.STRING -> row.put(key, it.nextString())
                            android.util.JsonToken.NUMBER -> row.put(key, it.nextString().toLong())
                            else -> error("Non-scalar journal field")
                        }
                    }
                    it.endObject()
                    rows.add(strictRow(row, sequence)); sequence = row.getLong("sequence")
                }
                it.endArray()
                if (epoch != null) it.endObject()
                require(it.peek() == android.util.JsonToken.END_DOCUMENT)
            }
            return epoch to rows
        }
    }
    // Accessed only under diskLock. Another store or a failed write can change the
    // file, so reuse the parsed rows only on a byte-for-byte match, never by mtime.
    private var validatedBytes: ByteArray? = null
    private var validatedRows: List<JSONObject> = emptyList()
    private fun readRows(): List<JSONObject> {
        val input = try { file.openRead() } catch (missing: java.io.FileNotFoundException) {
            if (file.baseFile.exists()) throw missing else return emptyList()
        }
        return input.use {
            require(it.channel.size() <= MAX_BYTES)
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val n = it.read(buffer)
                if (n < 0) break
                require(out.size() + n <= MAX_BYTES)
                out.write(buffer, 0, n)
            }
            val bytes = out.toByteArray()
            if (validatedBytes?.contentEquals(bytes) != true) {
                val (storedEpoch, rows) = decodeSnapshot(bytes)
                epoch = storedEpoch
                validatedRows = rows
                validatedBytes = bytes
            }
            validatedRows
        }
    }
    var recoveredTasks: List<TaskSummary> = synchronized(diskLock) {
        try {
            val recovered = linkedMapOf<TaskId, TaskSummary>()
            val rows = readRows()
            rows.forEach { row ->
                val id = TaskId(row.getString("id"))
                if (row.has("state")) {
                    val state = TaskState.valueOf(row.getString("state"))
                    val terminal = state in setOf(TaskState.SUCCEEDED, TaskState.ACTION_VERIFIED, TaskState.UNVERIFIED, TaskState.NEEDS_USER, TaskState.FAILED, TaskState.CANCELLED)
                    recovered[id] = TaskSummary(id, row.optString("parent").takeIf(String::isNotEmpty)?.let(::TaskId),
                        TaskSource.valueOf(row.getString("source")), if (terminal) state else TaskState.NEEDS_REVIEW,
                        row.getLong("sequence"), if (terminal) TaskOutcome.valueOf(row.getString("outcome")) else null,
                        WorkerKind(row.getString("role")), TaskPriority.valueOf(row.getString("priority")))
                } else if (id !in recovered) {
                    recovered[id] = TaskSummary(id, null,
                        if (row.has("producer")) TaskSource.valueOf(row.getString("producer")) else TaskSource.NATIVE,
                        TaskState.NEEDS_REVIEW, row.getLong("sequence"))
                }
            }
            // A native terminal result does not reconcile an independent browser/skill
            // producer; retained before-effect evidence must remain visibly unresolved.
            rows.filter { it.has("producer") || it.has("fence") }.forEach { row ->
                val id = TaskId(row.getString("id"))
                recovered[id]?.let { recovered[id] = it.copy(state = TaskState.NEEDS_REVIEW, outcome = null) }
            }
            recovered.values.toList()
        } catch (error: Exception) { failed("RECOVERY_FAILED", error); emptyList() }
    }
        private set

    /** Explicit destructive metadata reset only; never interprets history as execution authority. */
    internal fun clearMetadataHistory(isIdle: () -> Boolean): Boolean = synchronized(diskLock) {
        if (!isIdle()) return@synchronized false
        try {
            val freshEpoch = java.util.UUID.randomUUID().toString()
            // History clearing is NEVER a replay/reconciliation decision. Preserve old external
            // uncertainty and every operation fence, including PAGE_OBSERVED (not provider proof).
            val retained = readRows().filter { it.has("fence") || it.has("producer") }
            epoch = freshEpoch
            val bytes = snapshotBytes(retained)
            writeVerified(bytes)
            check(epoch == freshEpoch)
            // Only this explicit, owner-confirmed metadata reset removes completed archives.
            completedSegments().forEach { check(it.delete()) }
            recoveredTasks = retained.groupBy { it.getString("id") }.map { (id, rows) ->
                TaskSummary(TaskId(id), null, TaskSource.BROWSER, TaskState.NEEDS_REVIEW, rows.last().getLong("sequence"))
            }
            shared.failureCause = null
            health = "HEALTHY"
            true
        } catch (error: Exception) { failed("COMMIT_FAILED", error); false }
    }

    private fun writeVerified(bytes: ByteArray) {
        val stream = file.startWrite()
        try { stream.write(bytes); stream.fd.sync(); file.finishWrite(stream) }
        catch (error: Exception) { file.failWrite(stream); throw error }
        afterCommit()
        val committed = readRows()
        check(snapshotBytes(committed).contentEquals(bytes))
        val directory = android.system.Os.open(file.baseFile.parentFile!!.absolutePath,
            android.system.OsConstants.O_RDONLY, 0)
        try {
            check(android.system.OsConstants.S_ISDIR(android.system.Os.fstat(directory).st_mode))
            android.system.Os.fsync(directory)
        } finally { android.system.Os.close(directory) }
    }
    private fun snapshotBytes(rows: List<JSONObject>): ByteArray {
        val array = JSONArray(rows).toString()
        return (epoch?.let { "{\"epoch\":\"$it\",\"rows\":$array}" } ?: array).toByteArray(Charsets.UTF_8)
    }

    private fun completedSegments(): List<File> {
        val prefix = file.baseFile.name + ".completed-"
        return requireNotNull(file.baseFile.parentFile!!.listFiles()).filter {
            it.name.startsWith(prefix) && it.name.removePrefix(prefix).matches(Regex("[0-9]+[.]json"))
        }
    }

    // Pressure from terminal but unverified tasks must not disable every future command.
    // Persist their complete receipt groups before retiring them from the active index.
    // A crash before the index commit leaves the originals in place. An archive is never
    // a source of dispatch authority, a retry instruction, or a successful task verdict.
    private fun archiveCompleted(rows: List<JSONObject>) {
        val bytes = snapshotBytes(rows)
        decode(bytes)
        val target = File(file.baseFile.parentFile, file.baseFile.name + ".completed-" + rows.last().getLong("sequence") + ".json")
        val segment = AtomicFile(target)
        if (!target.exists()) {
            val output = segment.startWrite()
            try { output.write(bytes); output.fd.sync(); segment.finishWrite(output) }
            catch (e: Exception) { segment.failWrite(output); throw e }
        }
        check(target.length() == bytes.size.toLong() && segment.readFully().contentEquals(bytes))
        val directory = android.system.Os.open(target.parentFile!!.absolutePath, android.system.OsConstants.O_RDONLY, 0)
        try { android.system.Os.fsync(directory) } finally { android.system.Os.close(directory) }
    }

    private fun append(row: JSONObject) = synchronized(diskLock) {
        check(health == "HEALTHY") { "Task journal unavailable; dispatch rejected ($failureCause)" }
        try {
            val previous = readRows()
            // A conflated asynchronous collector must not overwrite an accepted terminal summary
            // with an older RUNNING/CANCELLING snapshot it captured before synchronous commit.
            if (row.has("state")) {
                val latest = previous.lastOrNull { it.optString("id") == row.optString("id") && it.has("state") }
                val terminal = terminalStates
                if (latest?.optString("state") in terminal && row.optString("state") !in terminal)
                    return@synchronized
            }
            val sequence = Math.addExact(previous.lastOrNull()?.getLong("sequence") ?: 0L, 1L)
            require(sequence < Long.MAX_VALUE)
            row.put("version", if (row.has("fence")) 3 else 2).put("sequence", sequence)
            row.put("checksum", checksum(row))
            strictRow(row, sequence - 1)
            // Collapse an entire reconciled history into its latest terminal checkpoint. Never
            // discard only the terminal proof and leave intents that resurrect as NEEDS_REVIEW.
            // External producers have no reconciliation contract; uncertain native dispatches
            // (FAILED/CANCELLED/UNVERIFIED/NEEDS_USER) retain all their evidence as well.
            var candidate = previous + row
            fun compactable(history: List<JSONObject>): Boolean {
                val last = history.last()
                if (!last.has("state") || last.optString("state") !in terminalStates || history.any { it.has("producer") || it.has("fence") }) return false
                val dispatched = history.any { it.optString("stage") == ReceiptStage.DISPATCH_INTENT.name }
                return !dispatched || last.optString("state") in setOf("SUCCEEDED", "ACTION_VERIFIED")
            }
            // A status snapshot supersedes earlier status snapshots, never a receipt.
            // Keep every PREPARED, dispatch, producer and workflow fence, including those
            // from a full pre-upgrade journal. Preserve the original sequence numbers.
            val latestStatus = candidate.filter { it.has("state") }.associateBy { it.getString("id") }
            candidate = candidate.filter { !it.has("state") || latestStatus[it.getString("id")] === it }
            val histories = candidate.groupBy { it.getString("id") }
            val checkpoints = histories.filterValues(::compactable).mapValues { it.value.last() }
            candidate = candidate.filter { r -> checkpoints[r.getString("id")]?.let { it === r } ?: true }
            // History UI is bounded too: discard OLD reconciled checkpoints as whole histories,
            // never unresolved intent evidence. No historical row is ever execution authority.
            while (candidate.size > MAX_ROWS || snapshotBytes(candidate).size > MAX_BYTES) {
                val old = candidate.firstOrNull { it !== row && checkpoints[it.getString("id")] === it } ?: break
                candidate = candidate.filterNot { it.getString("id") == old.getString("id") }
            }
            if (candidate.size > MAX_ROWS || snapshotBytes(candidate).size > MAX_BYTES) {
                // Only terminal native groups can rotate. Never move in-flight tasks,
                // independent producer receipts, or any workflow replay fence.
                val terminal = candidate.groupBy { it.getString("id") }.values
                    .filter { group ->
                        group.last().optString("state") in terminalStates &&
                            group.none { it === row || it.has("producer") || it.has("fence") }
                    }.sortedBy { it.last().getLong("sequence") }
                val retiring = mutableSetOf<String>()
                var remaining = candidate.size
                for (group in terminal) {
                    retiring.add(group.first().getString("id"))
                    remaining -= group.size
                    if (remaining <= MAX_ROWS * 3 / 4) break
                }
                val (closed, live) = candidate.partition { it.getString("id") in retiring }
                require(closed.isNotEmpty() && live.size <= MAX_ROWS && snapshotBytes(live).size <= MAX_BYTES)
                archiveCompleted(closed)
                candidate = live
            }
            require(candidate.size <= MAX_ROWS)
            val bytes = snapshotBytes(candidate)
            require(bytes.size <= MAX_BYTES)
            writeVerified(bytes)
        } catch (error: Exception) {
            failed("COMMIT_FAILED", error)
            throw IllegalStateException("Task journal unavailable; dispatch rejected ($failureCause)", error)
        }
    }
    fun record(id: TaskId, stage: ReceiptStage, step: Long = 0, capability: TaskCapability? = null) {
        val row = JSONObject().put("id", id.value).put("stage", stage.name).put("step", step)
        capability?.let { row.put("capability", it.name) }; append(row)
    }
    /** Native callback only: no model arguments, values, URLs or observations cross this boundary.
     * An independent producer has no terminal reconciliation; its intent stays NEEDS_REVIEW.
     */
    internal fun recordExternalProducer(owner: TaskId, producer: TaskSource) = synchronized(diskLock) {
        require(producer == TaskSource.BROWSER || producer == TaskSource.SKILL)
        append(JSONObject().put("id", owner.value).put("stage", ReceiptStage.DISPATCH_INTENT.name)
            .put("step", 0).put("capability", TaskCapability.UI_WRITE.name).put("producer", producer.name))
    }
    /** Opaque receipts only; no values, value hashes, URL, locator or config is persisted. */
    data class OperationFence(val task: String, val workflow: String, val operation: String, val step: Int, val state: String)
    fun operationFences(): List<OperationFence> = synchronized(diskLock) {
        check(health == "HEALTHY") { "Journal unavailable" }
        try { readRows().filter { it.has("fence") }.groupBy { it.getString("operation") }.values.map { history ->
            val r = history.last()
            OperationFence(r.getString("id"), r.getString("workflow"), r.getString("operation"), r.getInt("step"), r.getString("fence"))
        } } catch (e: Exception) { failed("RECOVERY_FAILED", e); throw e }
    }
    fun hasUncertainWorkflowEffects(): Boolean = operationFences().any { it.state == "INTENT_COMMITTED" }
    internal fun commitWorkflowIntent(owner: TaskId, workflow: String, operation: String, step: Int) = synchronized(diskLock) {
        val fences = operationFences()
        check(fences.none { it.operation == operation }) { "Operation already attempted; no replay" }
        // New task/workflow IDs cannot evade uncertainty. No automatic reset/retry API exists.
        check(fences.none { it.state == "INTENT_COMMITTED" }) { "Uncertain effect requires manual review; automatic repeat blocked" }
        append(JSONObject().put("id", owner.value).put("workflow", workflow).put("operation", operation)
            .put("step", step).put("fence", "INTENT_COMMITTED").put("assurance", "NONE"))
    }
    internal fun observeWorkflowField(owner: TaskId, operation: String) = synchronized(diskLock) {
        val prior = operationFences().single { it.operation == operation }
        check(prior.task == owner.value && prior.state == "INTENT_COMMITTED")
        append(JSONObject().put("id", owner.value).put("workflow", prior.workflow).put("operation", operation)
            .put("step", prior.step).put("fence", "PAGE_OBSERVED").put("assurance", "PAGE_OBSERVED"))
    }
    /** Native explicit duplication-risk review, not completion evidence or approval to dispatch.
     * Old operation identities remain permanently non-replayable; new work needs new exact review.
     */
    internal fun acknowledgeWorkflowRetry(expectedOperations: Set<String>) = synchronized(diskLock) {
        val pending = operationFences().filter { it.state == "INTENT_COMMITTED" }
        check(pending.isNotEmpty() && pending.map { it.operation }.toSet() == expectedOperations) { "Recovery review changed" }
        pending.forEach { prior ->
            append(JSONObject().put("id", prior.task).put("workflow", prior.workflow).put("operation", prior.operation)
                .put("step", prior.step).put("fence", "RETRY_REVIEWED").put("assurance", "USER_REPORTED"))
        }
    }
    fun recordSummary(summary: TaskSummary) {
        val row = JSONObject().put("id", summary.id.value).put("state", summary.state.name)
            .put("source", summary.source.name).put("role", summary.role.value).put("priority", summary.priority.name)
        summary.parent?.let { row.put("parent", it.value) }
        summary.outcome?.let { row.put("outcome", it.name) }; append(row)
    }
}

/** Inherited by native adapters; does not confer capabilities beyond the immutable core scope. */
class NativeTaskExecution(val context: TaskContext, private val journal: TaskJournalStore) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<NativeTaskExecution>
    private val step = AtomicLong()
    fun checkActive() = context.checkActive()
    fun beforeEffect(capability: TaskCapability): Long {
        context.beforeAction(capability)
        val next = step.incrementAndGet()
        journal.record(context.taskId, ReceiptStage.DISPATCH_INTENT, next, capability)
        context.emit(next, capability, ReceiptStage.DISPATCH_INTENT)
        context.checkActive()
        return next
    }
    fun blocked(capability: TaskCapability): PermissionTicket {
        val next = step.incrementAndGet()
        journal.record(context.taskId, ReceiptStage.BLOCKED, next, capability)
        context.emit(next, capability, ReceiptStage.BLOCKED)
        return PermissionTicket(TicketBinding(context.taskId, context.taskEpoch,
            context.stopGeneration, next, System.nanoTime() / 1_000_000 + 60_000), capability)
    }
}
