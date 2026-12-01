package com.helix.runtime.cli.app

import com.helix.core.model.ModelEvent
import com.helix.runtime.cli.client.CliModelEventCodec
import com.helix.runtime.cli.client.CliModelJobRecord
import com.helix.runtime.cli.client.CliModelJobState
import com.helix.runtime.cli.client.CliModelRequestCodec
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@Suppress("TooManyFunctions") // Durable record/payload operations share one storage owner.
internal class CodexPayloadJobStore(
    private val root: File,
) {
    private val records = CodexModelJobStore(File(root, "provider-v1"))
    private val payloads = CodexPayloadFiles(File(File(root, "provider-v1"), "codex-model-jobs"))
    val previewFile = File(root, "model-preview.tmp")

    fun load(jobId: String) = records.load(jobId)

    fun put(record: CliModelJobRecord) = records.put(record)

    fun canAcceptNew(incomingBytes: Int) = incomingBytes > 0 && records.canAcceptNew()

    fun hasRetainedEvidence(): Boolean = records.hasRetainedEvidence()

    fun recoverInterrupted(now: Long) {
        records.recoverInterrupted(now)
        File(File(root, "provider-v1"), "codex-model-jobs").listFiles()?.forEach { directory ->
            val record = runCatching { records.load(directory.name) }.getOrNull()
            if (record?.state?.terminal == true && record.reconciledAtEpochMillis != null) {
                payloads.delete(record.jobId)
            }
        }
    }

    fun discardUnsubmitted(jobId: String) {
        val directory = File(File(File(root, "provider-v1"), "codex-model-jobs"), jobId)
        if (!File(directory, "record.json").exists()) {
            payloads.delete(jobId)
            // A failed/corrupt record is retained for review; remove only an empty request directory.
            if (directory.listFiles()?.isEmpty() == true) check(directory.delete())
        }
    }

    fun expireEvidence(now: Long) = records.expireEvidence(now)

    fun putRequest(
        jobId: String,
        bytes: ByteArray,
    ) = payloads.putRequest(jobId, bytes)

    fun loadRequest(jobId: String): ByteArray = payloads.loadRequest(jobId)

    fun putOutput(
        jobId: String,
        bytes: ByteArray,
    ) = payloads.putOutput(jobId, bytes)

    fun loadOutput(jobId: String): ByteArray? = payloads.loadOutput(jobId)

    fun writeEvents(
        jobId: String,
        events: List<ModelEvent>,
        publish: (() -> Unit) -> Unit,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        payloads.writeOutput(jobId, publish) { output ->
            CliModelEventCodec.encodeTo(events, java.security.DigestOutputStream(output, digest))
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** The opened inode survives a concurrent ACK cleanup; no full payload copy is retained. */
    @Suppress("TooGenericExceptionCaught") // Close the descriptor on every failure, then rethrow unchanged.
    fun openVerifiedOutput(record: CliModelJobRecord): java.io.InputStream? {
        val input = payloads.openOutput(record.jobId) ?: return null
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var count = input.read(buffer)
            while (count != -1) {
                digest.update(buffer, 0, count)
                count = input.read(buffer)
            }
            require(input.channel.position() > 0)
            require(digest.digest().joinToString("") { "%02x".format(it) } == record.outputSha256)
            input.channel.position(0)
            return input
        } catch (failure: Exception) {
            input.close()
            throw failure
        }
    }

    fun finishReconcile(
        record: CliModelJobRecord,
        now: Long,
    ): CliModelJobRecord {
        records.expireEvidence(now)
        val current = requireNotNull(load(record.jobId))
        require(current.state.terminal && current.requestSha256 == record.requestSha256) {
            "Cannot acknowledge a live or foreign execution"
        }
        require(current.state == CliModelJobState.EVIDENCE_EXPIRED || current.outputSha256 == record.outputSha256)
        if (current.state == CliModelJobState.EVIDENCE_EXPIRED) return current
        payloads.validateCleanup(record.jobId)
        val acknowledged = current.copy(reconciledAtEpochMillis = current.reconciledAtEpochMillis ?: now)
        put(acknowledged)
        payloads.delete(record.jobId)
        return acknowledged
    }

    companion object {
        const val MAX_PAYLOAD_BYTES = 64L * 1024L * 1024L
    }
}

internal sealed interface CodexPayloadSubmit {
    data class Accepted(
        val record: CliModelJobRecord,
    ) : CodexPayloadSubmit

    data class Duplicate(
        val record: CliModelJobRecord,
    ) : CodexPayloadSubmit

    data object RequestMismatch : CodexPayloadSubmit

    data object Busy : CodexPayloadSubmit

    data object JournalFull : CodexPayloadSubmit
}

internal data class CodexReconcile(
    val record: CliModelJobRecord,
    val payload: java.io.InputStream?,
)

@Suppress("TooManyFunctions") // Submission, publication, cancellation and result acknowledgement share one lock.
internal class CodexPayloadJobRunner(
    private val store: CodexPayloadJobStore,
    private val execute: (ByteArray, SubscriptionCancellation) -> CodexModelExecution,
    private val clock: () -> Long = System::currentTimeMillis,
    private val worker: ExecutorService = Executors.newSingleThreadExecutor(),
    private val executeStreaming: (
        (ByteArray, SubscriptionCancellation, (List<ModelEvent>) -> Unit) -> CodexModelExecution
    )? = null,
) : AutoCloseable {
    private val lock = Any()
    private var activeJobId: String? = null
    private var cancellation: SubscriptionCancellation? = null
    private var closed = false
    private val progress = CodexJobProgress(store.previewFile)

    init {
        progress.clear()
        store.recoverInterrupted(clock())
    }

    @Suppress("TooGenericExceptionCaught") // Clean up only our unsubmitted payload, then rethrow the original failure.
    fun submit(
        jobId: String,
        requestSha256: String,
        payload: ByteArray,
    ): CodexPayloadSubmit =
        synchronized(lock) {
            store.load(jobId)?.let { existing ->
                return@synchronized if (existing.requestSha256 == requestSha256) {
                    CodexPayloadSubmit.Duplicate(existing)
                } else {
                    CodexPayloadSubmit.RequestMismatch
                }
            }
            require(sha256(payload) == requestSha256) { "request hash mismatch" }
            CliModelRequestCodec.decode(payload)
            if (closed || activeJobId != null) return@synchronized CodexPayloadSubmit.Busy
            if (!store.canAcceptNew(payload.size)) return@synchronized CodexPayloadSubmit.JournalFull
            progress.clear()
            val pending = CliModelJobRecord(jobId, requestSha256, CliModelJobState.PENDING, clock())
            try {
                store.putRequest(jobId, payload)
                store.put(pending)
            } catch (failure: Exception) {
                runCatching { store.discardUnsubmitted(jobId) }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
            activeJobId = jobId
            val stop = SubscriptionCancellation().also { cancellation = it }
            try {
                worker.submit {
                    try {
                        runJob(pending, stop)
                    } finally {
                        synchronized(lock) {
                            if (activeJobId == jobId) {
                                activeJobId = null
                                progress.clear()
                            }
                            if (cancellation === stop) cancellation = null
                        }
                    }
                }
            } catch (failure: java.util.concurrent.RejectedExecutionException) {
                activeJobId = null
                store.put(pending.copy(state = CliModelJobState.FAILED, terminalAtEpochMillis = clock()))
                throw failure
            }
            CodexPayloadSubmit.Accepted(pending)
        }

    fun query(jobId: String): CliModelJobRecord? =
        synchronized(lock) {
            store.expireEvidence(clock())
            store.load(jobId)
        }

    /** Stops submit/ACK races, but never stops an execution merely to reclaim its evidence. */
    fun pruneReplay(
        candidates: List<com.helix.runtime.cli.client.CliReplayEntry>,
        maintenance: AntigravityReplayMaintenance,
    ): com.helix.runtime.cli.client.CliReplayPruneResult =
        synchronized(lock) {
            if (closed || activeJobId != null || store.hasRetainedEvidence()) {
                com.helix.runtime.cli.client
                    .CliReplayPruneResult(0, candidates.size, 0, 0, busy = true)
            } else {
                maintenance.prune(candidates)
            }
        }

    fun readProgress(
        jobId: String,
        offset: Int,
    ): List<ModelEvent> =
        synchronized(lock) {
            require(offset >= 0)
            if (activeJobId != jobId || store.load(jobId)?.state != CliModelJobState.RUNNING) {
                emptyList()
            } else {
                progress.read(offset)
            }
        }

    fun cancel(jobId: String): CliModelJobRecord? {
        var resource: java.io.Closeable? = null
        val outcome =
            synchronized(lock) {
                val record = store.load(jobId) ?: return@synchronized null
                if (record.state.terminal) return@synchronized record
                // A queued job can be stopped before execution; a running one needs real worker exit.
                val requested =
                    if (record.state == CliModelJobState.PENDING) {
                        record.copy(state = CliModelJobState.CANCELLED, terminalAtEpochMillis = clock())
                    } else {
                        record.copy(state = CliModelJobState.CANCEL_REQUESTED)
                    }
                store.put(requested)
                if (activeJobId == jobId) resource = cancellation?.request()
                requested
            }
        // A backend close may wait for a worker that publishes progress under lock.
        // The sticky intent and exact resource were already captured; no newer job can be cancelled here.
        resource?.close()
        return outcome
    }

    fun prepareReconcile(jobId: String): CodexReconcile? =
        synchronized(lock) {
            store.expireEvidence(clock())
            val record = store.load(jobId) ?: return@synchronized null
            val payload =
                if (record.state == CliModelJobState.SUCCEEDED && record.reconciledAtEpochMillis == null) {
                    store.openVerifiedOutput(record)
                } else {
                    null
                }
            CodexReconcile(record, payload)
        }

    fun acknowledgeResult(
        jobId: String,
        identity: String,
    ): CliModelJobRecord? =
        synchronized(lock) {
            val record = store.load(jobId)
            if (record == null || !record.state.terminal ||
                identity != record.requestSha256 + ":" + record.outputSha256.orEmpty()
            ) {
                null
            } else {
                store.finishReconcile(record, clock())
            }
        }

    fun finishReconcile(record: CliModelJobRecord): CliModelJobRecord =
        synchronized(lock) {
            store.finishReconcile(record, clock())
        }

    override fun close() {
        val job =
            synchronized(lock) {
                closed = true
                activeJobId
            }
        try {
            job?.let(::cancel)
        } finally {
            // cancel closes the transport. Let the worker persist its terminal record on exit.
            worker.shutdown()
        }
    }

    @Suppress("TooGenericExceptionCaught") // Persist failure after any result-publication error; never return success.
    private fun runJob(pending: CliModelJobRecord, stop: SubscriptionCancellation) {
        synchronized(lock) {
            val live = store.load(pending.jobId)
            if (live == null || live.state != CliModelJobState.PENDING) {
                if (activeJobId == pending.jobId) activeJobId = null
                return
            }
            store.put(live.copy(state = CliModelJobState.RUNNING))
        }
        val result =
            runCatching {
                val bytes = store.loadRequest(pending.jobId)
                stop.checkActive()
                executeStreaming?.invoke(bytes, stop) { chunk ->
                    synchronized(lock) {
                        if (activeJobId == pending.jobId &&
                            store.load(pending.jobId)?.state == CliModelJobState.RUNNING
                        ) {
                            progress.append(chunk)
                        }
                    }
                } ?: execute(bytes, stop)
            }.mapCatching { execution ->
                // Malformed output must settle this job, not leave the runner permanently busy.
                try {
                    execution.model to
                        store.writeEvents(pending.jobId, execution.events) { publish ->
                            publishIfRunning(pending.jobId, publish)
                        }
                } finally {
                    (execution.events as? java.io.Closeable)?.close()
                }
            }
        finishJob(pending, result)
    }

    @Suppress("TooGenericExceptionCaught") // Failed durable publication must remain failed.
    private fun finishJob(pending: CliModelJobRecord, result: Result<Pair<String, String>>) {
        synchronized(lock) {
            val live = store.load(pending.jobId)
            if (live?.state == CliModelJobState.CANCEL_REQUESTED) {
                store.put(live.copy(state = CliModelJobState.CANCELLED, terminalAtEpochMillis = clock()))
            } else if (live != null && !live.state.terminal && result.isSuccess) {
                val (model, outputHash) = result.getOrThrow()
                try {
                    store.put(
                        live.copy(
                            state = CliModelJobState.SUCCEEDED,
                            terminalAtEpochMillis = clock(),
                            model = model,
                            outputSha256 = outputHash,
                        ),
                    )
                } catch (failure: Exception) {
                    store.put(live.copy(state = CliModelJobState.FAILED, terminalAtEpochMillis = clock()))
                    activeJobId = null
                    progress.clear()
                    throw failure
                }
            } else if (live != null && !live.state.terminal) {
                store.put(live.copy(state = CliModelJobState.FAILED, terminalAtEpochMillis = clock()))
            }
            if (activeJobId == pending.jobId) {
                activeJobId = null
                progress.clear()
            }
        }
    }

    private fun publishIfRunning(
        jobId: String,
        publish: () -> Unit,
    ) {
        synchronized(lock) {
            if (store.load(jobId)?.state == CliModelJobState.RUNNING) publish()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
