package com.hilex.app.proot

import com.hilex.core.storage.HelixStorage
import com.hilex.runtime.proot.ipc.DetachedJobBinding
import com.hilex.runtime.proot.ipc.ProotJobRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Local display receipts only. Browsing these facts never connects to the Runtime. */
internal class DetachedJobObservationStore(
    private val storage: HelixStorage,
) {
    fun observe(
        binding: DetachedJobBinding,
        record: ProotJobRecord,
    ) = storage.withTransaction {
        check(binding.jobId == record.jobId && binding.executionId == record.executionId)
        check(binding.inputManifestSha256 == record.inputManifestSha256)
        if (row(binding).disposed != null) return@withTransaction
        // Do not publish a late RUNNING reply after a terminal receipt was committed.
        if (record.state.isTerminal || row(binding).terminal == null) recordObservation(binding, record, false)
        if (!record.state.isTerminal) return@withTransaction
        val payload =
            buildJsonObject {
                put("version", 1)
                put("jobId", record.jobId)
                put("terminalCommit", requireNotNull(record.terminalCommit))
                put("state", record.state.wire)
                put("exitCode", record.exitCode)
            }.toString()
        appendOnce(binding, row(binding).terminal, payload, storage.runtimeJobs::recordTerminal)
    }

    /** Written only after imports, budget settlement and ownership release have completed. */
    fun settled(
        binding: DetachedJobBinding,
        record: ProotJobRecord,
    ) = storage.withTransaction {
        observe(binding, record)
        check(row(binding).disposed == null) { "Original Job was disposed as unknown" }
        appendOnce(
            binding,
            row(binding).settledCommit,
            requireNotNull(record.terminalCommit),
            storage.runtimeJobs::settle,
        )
        recordObservation(binding, record, true)
    }

    private fun recordObservation(
        binding: DetachedJobBinding,
        record: ProotJobRecord,
        settled: Boolean,
    ) {
        com.hilex.app.chat.JobObservationJournal(storage).record(
            com.hilex.tools.framework.JobObservation(
                observationBinding(binding),
                record.state.wire,
                record.state.isTerminal,
                record.state == com.hilex.runtime.proot.ipc.ProotJobState.ORPHANED,
                !(settled || row(binding).settledCommit != null),
                record.terminalCommit ?: record.state.wire,
                System.currentTimeMillis(),
                record.exitCode,
            ),
        )
    }

    private fun observationBinding(binding: DetachedJobBinding) =
        com.hilex.tools.framework.JobObservationBinding(
            binding.sessionId,
            binding.turnId,
            binding.toolCallId,
            "android-proot",
            binding.executionId,
            binding.jobId,
            binding.inputManifestSha256,
        )

    fun read(binding: DetachedJobBinding): DetachedCommandFacts? {
        row(binding).disposed?.let {
            val payload = Json.parseToJsonElement(it).jsonObject
            check(payload.getValue("executionId").jsonPrimitive.content == binding.executionId)
            check(payload.getValue("reason").jsonPrimitive.content == "RECORD_MISSING_AFTER_REBOOT")
            return DetachedCommandFacts("UNKNOWN", null, true)
        }
        return readTerminal(binding)
    }

    private fun readTerminal(binding: DetachedJobBinding): DetachedCommandFacts? {
        val row = row(binding)
        val terminal = row.terminal ?: return null
        val payload = Json.parseToJsonElement(terminal).jsonObject
        check(payload.getValue("version").jsonPrimitive.content == "1")
        check(payload.getValue("jobId").jsonPrimitive.content == binding.jobId)
        val settled = row.settledCommit
        check(settled == null || settled == payload.getValue("terminalCommit").jsonPrimitive.content)
        return DetachedCommandFacts(
            payload.getValue("state").jsonPrimitive.content,
            payload["exitCode"]?.jsonPrimitive?.intOrNull,
            settled != null,
        )
    }

    fun disposed(
        binding: DetachedJobBinding,
        boot: Int,
    ) {
        // Stable receipt does not change when a later retry runs after another reboot.
        storage.withTransaction {
            if (row(binding).disposed == null) {
                appendOnce(
                    binding,
                    null,
                    buildJsonObject {
                        put("executionId", binding.executionId)
                        put("bootCount", boot)
                        put("reason", "RECORD_MISSING_AFTER_REBOOT")
                    }.toString(),
                    storage.runtimeJobs::dispose,
                )
            }
            // The existing qualified reboot/missing-record disposition is not a Runtime success or terminal record.
            com.hilex.app.chat.JobObservationJournal(storage).record(
                com.hilex.tools.framework.JobObservation(
                    observationBinding(binding),
                    "UNKNOWN",
                    terminal = false,
                    requiresReview = true,
                    settlementPending = false,
                    revision = "disposed",
                    observedAtMillis = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun appendOnce(
        binding: DetachedJobBinding,
        existing: String?,
        payload: String,
        write: (String, String) -> Int,
    ) {
        if (existing == null) {
            check(write(binding.toolCallId, payload) == 1)
        } else {
            check(existing == payload) { "Original Job observation changed" }
        }
    }

    private fun row(binding: DetachedJobBinding) =
        requireNotNull(storage.runtimeJobs.proot(binding.toolCallId)).also {
            check(it.turnId == binding.turnId)
        }
}
