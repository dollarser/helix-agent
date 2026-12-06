package com.hilex.app.diagnostics

import android.annotation.SuppressLint
import android.app.Application
import com.hilex.core.policy.DiagnosticRedaction
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Trusted processes write diagnostics. The main process owns maintenance. */
@Suppress("TooManyFunctions") // Single main-process diagnostic facade for producers, settings and lifecycle.
internal object DiagnosticArchives {
    @Volatile private var owners: (() -> Set<String>)? = null

    @Volatile private var archive: DiagnosticArchive? = null

    @Volatile var failure: String? = null
        private set
    private val pending = DiagnosticWriteBuffer()
    private val scheduled = AtomicBoolean()
    private val dropped = AtomicLong()
    private var installed = false

    @Volatile private var maintenance: (suspend () -> Unit)? = null
    private val writer =
        ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, ArrayBlockingQueue(256)) {
            Thread(it, "diagnostic-archive").apply { isDaemon = true }
        }

    @Synchronized
    // Check commit success before marking a crash as durably archived; KTX edit returns Unit.
    @SuppressLint("UseKtx")
    fun install(application: Application, writerOnly: Boolean = false) {
        require(!android.os.Process.isIsolated())
        if (installed) return
        installed = true
        enqueue {
            archive =
                DiagnosticArchive(
                    application.noBackupFilesDir.toPath().resolve("diagnostic-archive"),
                    { owners?.invoke() },
                )
            if (writerOnly) {
                requireArchive().append(DiagnosticKind.LOG, "process.start", "{}")
                return@enqueue
            }
            requireArchive().clean()
            val evidence = ProcessEvidenceStore(application).read()
            if (evidence.crashAtMillis != null) {
                val seen = application.getSharedPreferences("diagnostic-archive", 0)
                if (seen.getLong("crashAt", 0) != evidence.crashAtMillis) {
                    val body = DiagnosticBundlePreview.collect(ProcessEvidenceStore(application)).encode()
                    if (requireArchive().append(DiagnosticKind.FAILURE, "process.crash", body)) {
                        check(seen.edit().putLong("crashAt", evidence.crashAtMillis).commit())
                    }
                }
            }
            requireArchive().append(DiagnosticKind.LOG, "process.start", "{}")
        }
        if (writerOnly) return
        Executors
            .newSingleThreadScheduledExecutor {
                Thread(it, "diagnostic-maintenance").apply { isDaemon = true }
            }.scheduleWithFixedDelay({ enqueue { clean() } }, 1, 1, TimeUnit.DAYS)
    }

    fun bindMaintenance(action: suspend () -> Unit) {
        maintenance = action
        enqueue { kotlinx.coroutines.runBlocking { action() } }
    }

    fun bindProtectedOwners(read: () -> Set<String>) {
        owners = read
        // Startup may have held all task-owned entries until Room was ready; revisit with durable facts.
        enqueue { requireArchive().clean() }
    }

    fun record(
        kind: DiagnosticKind,
        event: String,
        body: String,
        owner: String? = null,
        observedAt: Long? = null,
        sequence: Long? = null,
        context: DiagnosticContext = DiagnosticContext(),
    ) {
        // System logcat is live-only; the archive never accepts snapshot bodies.
        if (event.substringBefore('.') == "logcat") return
        if (body.length > DiagnosticArchive.MAX_BODY_BYTES ||
            body.toByteArray().size > DiagnosticArchive.MAX_BODY_BYTES
        ) {
            dropped.incrementAndGet()
            failure = "DIAGNOSTIC_EVENT_TOO_LARGE"
            return
        }
        val record =
            DiagnosticArchive.observe(
                kind,
                event,
                DiagnosticRedaction.redact(body),
                owner,
                observedAt ?: System.currentTimeMillis(),
                sequence,
                context,
            )
        if (!pending.offer(record)) {
            dropped.incrementAndGet()
            failure = "DIAGNOSTIC_QUEUE_FULL"
        } else {
            scheduleDrain()
        }
    }

    private fun scheduleDrain() {
        if (scheduled.compareAndSet(false, true)) {
            val accepted =
                enqueue {
                    try {
                        pending.flush({ requireArchive().appendBatch(it) }) {}
                    } finally {
                        scheduled.set(false)
                        if (pending.hasPending()) scheduleDrain()
                    }
                }
            if (!accepted) scheduled.set(false)
        }
    }

    fun operation(
        stage: String,
        type: String,
    ) = record(
        DiagnosticKind.FAILURE,
        "operation.failure",
        buildJsonObject {
            put("stage", stage)
            put("exceptionType", type.take(160))
        }.toString(),
    )

    fun status(): DiagnosticArchiveStatus =
        requireArchive().status().let {
            it.copy(dropped = it.dropped + dropped.get())
        }

    fun configure(policy: DiagnosticRetention) = requireArchive().configure(policy)

    fun pin(
        id: String,
        pinned: Boolean,
    ) = requireArchive().pin(id, pinned)

    fun detail(id: String): String? = requireArchive().inspect(id)

    fun sessionActivity(checkpoint: () -> Unit) = requireArchive().sessionActivity(checkpoint)

    fun query(
        filter: DiagnosticFilter = DiagnosticFilter(),
        cursor: DiagnosticCursor? = null,
        limit: Int = 100,
        checkpoint: () -> Unit = {
        },
    ) = requireArchive().query(filter, cursor, limit, checkpoint)

    fun clear(filter: DiagnosticFilter) =
        pending.flush({ requireArchive().appendBatch(it) }) {
            requireArchive().clear(filter)
        }

    fun export(
        filter: DiagnosticFilter,
        checkpoint: () -> Unit = {},
        line: (String) -> Unit,
    ) = pending.flush({ requireArchive().appendBatch(it) }) {
        requireArchive().export(filter, checkpoint, line)
    }

    fun clean() {
        requireArchive().clean()
        maintenance?.let { action -> kotlinx.coroutines.runBlocking { action() } }
    }

    private fun requireArchive(): DiagnosticArchive = checkNotNull(archive) { "DIAGNOSTICS_NOT_READY" }

    // Diagnostic failure is visible in status and never changes execution success.
    @Suppress("TooGenericExceptionCaught")
    private fun enqueue(action: () -> Unit): Boolean {
        try {
            writer.execute {
                try {
                    action()
                } catch (_: Exception) {
                    failure = "DIAGNOSTIC_STORAGE_FAILED"
                }
            }
            return true
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            dropped.incrementAndGet()
            failure = "DIAGNOSTIC_QUEUE_FULL"
            return false
        }
    }
}

/** Producers never wait for disk. A clear/export drains exactly the prefix present when it acquired the writer lock. */
internal class DiagnosticWriteBuffer {
    private val pending = ArrayBlockingQueue<DiagnosticRecord>(256)

    fun offer(record: DiagnosticRecord): Boolean = pending.offer(record)

    fun hasPending(): Boolean = pending.isNotEmpty()

    @Synchronized
    fun <T> flush(
        write: (List<DiagnosticRecord>) -> Unit,
        after: () -> T,
    ): T {
        var remaining = pending.size
        while (remaining > 0) {
            val batch = ArrayList<DiagnosticRecord>(32)
            remaining -= pending.drainTo(batch, minOf(32, remaining))
            write(batch)
        }
        return after()
    }
}
