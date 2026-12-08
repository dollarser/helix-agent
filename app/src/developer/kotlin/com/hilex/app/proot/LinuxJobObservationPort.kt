package com.hilex.app.proot

import android.content.Context
import com.hilex.core.storage.HelixStorage
import com.hilex.runtime.proot.client.DetachedJobClient
import com.hilex.runtime.proot.ipc.DetachedJobBinding
import com.hilex.runtime.proot.ipc.ProotJobRecord
import com.hilex.runtime.proot.ipc.ProotJobState
import com.hilex.tools.framework.ExecutionOwnership
import com.hilex.tools.framework.JobObservation
import com.hilex.tools.framework.JobObservationBinding
import com.hilex.tools.framework.JobObservationPort

/** Read-only original-identity adapter. It never owns a reconciliation permit or calls cancel/submit/collect. */
internal class LinuxJobObservationPort(
    private val resolveOriginal: (String, String) -> DetachedJobBinding,
    private val queryOriginal: (DetachedJobBinding) -> ProotJobRecord?,
    private val observe: (DetachedJobBinding, ProotJobRecord) -> Unit,
    private val isSettled: (DetachedJobBinding) -> Boolean,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) : JobObservationPort {
    override fun resolve(
        sessionId: String,
        handle: String,
    ): JobObservationBinding = resolveOriginal(sessionId, handle).observationBinding()

    override fun isCurrent(binding: JobObservationBinding): Boolean =
        try {
            resolveOriginal(binding.sessionId, binding.handle).observationBinding() == binding
        } catch (_: ExecutionOwnership.ControlBindingRejected) {
            false
        }

    override fun query(binding: JobObservationBinding): JobObservation? {
        val original = resolveOriginal(binding.sessionId, binding.handle)
        require(original.observationBinding() == binding) { "JOB_BINDING_CHANGED" }
        val record = queryOriginal(original) ?: return null
        require(
            original.jobId == record.jobId && original.executionId == record.executionId &&
                original.inputManifestSha256 == record.inputManifestSha256,
        ) { "JOB_REPLY_BINDING_CHANGED" }
        observe(original, record)
        return JobObservation(
            binding = binding,
            state = record.state.wire,
            terminal = record.state.isTerminal,
            requiresReview = record.state == ProotJobState.ORPHANED,
            settlementPending = !isSettled(original),
            revision = record.terminalCommit ?: record.state.wire,
            observedAtMillis = nowMillis(),
            exitCode = record.exitCode,
            elapsedDurationMillis = record.elapsedDurationMs,
        )
    }

    private fun DetachedJobBinding.observationBinding() =
        JobObservationBinding(
            sessionId,
            turnId,
            toolCallId,
            "android-proot",
            executionId,
            jobId,
            inputManifestSha256,
        )

    companion object {
        fun create(
            context: Context,
            storage: HelixStorage,
        ): LinuxJobObservationPort {
            val bindings = ProotJobBindingStore(storage)
            val client = DetachedJobClient(context)
            val receipts = DetachedJobObservationStore(storage)
            return LinuxJobObservationPort(
                bindings::resolveDetachedForAdmission,
                { client.query(it).record },
                receipts::observe,
                { receipts.read(it)?.settled == true },
            )
        }
    }
}
