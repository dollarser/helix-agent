package com.hilex.app.proot

import android.content.Context
import android.os.SystemClock
import com.helix.core.storage.HelixStorage
import com.helix.runtime.proot.client.DetachedJobClient
import com.helix.runtime.proot.ipc.DetachedJobBinding
import com.helix.runtime.proot.ipc.ProotJobRecord
import com.helix.runtime.proot.ipc.ProotJobState
import com.helix.tools.framework.ExecutionOwnership
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.CancellationException

/** User deletion stops the original execution; it neither collects outputs nor replays a command. */
internal object DetachedJobDeletion {
    fun stopSession(
        context: Context,
        storage: HelixStorage,
        sessionId: String,
        ownership: ExecutionOwnership,
    ) {
        val bindings = ProotJobBindingStore(storage)
        val observations = DetachedJobObservationStore(storage)
        val client = DetachedJobClient(context)
        // Write-ahead facts, not the bounded recent-jobs projection or the start ToolResult:
        // both AUTO and BACKGROUND can outlive their originating Turn.
        lateinit var jobs: List<com.helix.core.storage.entity.AuditEventEntity>
        storage.withTransaction {
            jobs = storage.auditEvents.listByCorrelationAndType(sessionId, "proot.job_prepared")
            storage.turns.countForDeletion(sessionId)
        }
        stopEach(jobs) { job ->
            check(job.actor == "platform")
            val callId = job.id.removePrefix("proot-job-")
            val payload = bindings.resolve(callId)
            val turnId = payload.getValue("turnId").jsonPrimitive.content
            val call = requireNotNull(storage.toolCalls.byTurnAndCallId(turnId, callId))
            if (call.name != DetachedJobTools.START) {
                check(payload["executionMode"]?.jsonPrimitive?.content != "DETACHED")
                return@stopEach
            }
            val binding = bindings.resolveDetachedForAdmission(sessionId, callId)
            val originalBoot = payload["bootCount"]?.jsonPrimitive?.intOrNull
            withOriginalOwner(ownership, binding) {
                val result = storage.toolResults.byToolCall(call.id)
                if (neverSubmitted(call.state, result?.status, result?.summary)) {
                    return@withOriginalOwner
                }
                verifyExit(
                    observations.read(binding),
                    rebooted = {
                        DetachedJobBootProof.canSettle(
                            storage,
                            binding,
                            originalBoot,
                            DetachedJobBootProof.current(context),
                        )
                    },
                    stop = { observations.observe(binding, stopAndVerify(binding, client::cancel, client::query)) },
                )
            }
        }
    }

    internal fun neverSubmitted(
        callState: String,
        status: String?,
        summary: String?,
    ): Boolean = callState == "FAILED" && status == "FAILED" && summary in DetachedJobLaunch.NO_START_REFUSALS

    // Preserve the original storage, admission or IPC failure while attempting the other independent Jobs.
    @Suppress("TooGenericExceptionCaught")
    internal fun <T> stopEach(
        jobs: List<T>,
        stop: (T) -> Unit,
    ) {
        var first: RuntimeException? = null
        for (job in jobs) {
            checkInterrupted()
            try {
                stop(job)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: RuntimeException) {
                checkInterrupted()
                if (first == null) first = failure else first.addSuppressed(failure)
            }
        }
        first?.let { throw it }
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    internal fun verifyExit(
        receipt: DetachedCommandFacts?,
        rebooted: () -> Boolean,
        stop: () -> Unit,
    ) {
        if (receipt?.settled == true || receipt?.let { ProotJobState.fromWire(it.state).provesExit() } == true) return
        if (!rebooted()) stop()
    }

    internal fun withOriginalOwner(
        ownership: ExecutionOwnership,
        binding: DetachedJobBinding,
        verify: () -> Unit,
    ) {
        val owner = ExecutionOwnership.Owner(binding.executionId, binding.jobId)
        // Take the same lane as collect/cancel even if the host owner file is missing. Absence is not exit.
        check(
            ownership.withOriginalControl(owner) { permit ->
                verify()
                check(permit == null || permit.settle()) { "Original Job ownership changed" }
            },
        ) { "Original Job control busy" }
    }

    internal fun stopAndVerify(
        binding: DetachedJobBinding,
        cancel: (DetachedJobBinding) -> DetachedJobClient.Reply,
        query: (DetachedJobBinding) -> DetachedJobClient.Reply,
        now: () -> Long = SystemClock::elapsedRealtime,
        pause: (Long) -> Unit = Thread::sleep,
    ): ProotJobRecord {
        val deadline = now() + 30_000L
        // Bound CANCEL is idempotent for completed work and fences even a pending submission.
        cancel(binding)
        while (true) {
            val record = checkNotNull(query(binding).record) { "Original Job exit unverified" }
            check(
                record.jobId == binding.jobId && record.executionId == binding.executionId &&
                    record.inputManifestSha256 == binding.inputManifestSha256,
            ) { "Original Job changed" }
            if (record.state.provesExit()) return record
            check(record.state != ProotJobState.ORPHANED) { "Original Job exit unknown; reboot required" }
            val remaining = deadline - now()
            check(remaining > 0) { "Original Job has not stopped" }
            pause(minOf(remaining, 250L))
        }
    }

    private fun ProotJobState.provesExit() = isTerminal && this != ProotJobState.ORPHANED
}
