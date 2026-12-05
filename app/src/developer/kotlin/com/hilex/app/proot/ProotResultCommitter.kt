package com.hilex.app.proot

import android.os.RemoteException
import com.hilex.app.diagnostics.runObservationSink
import com.hilex.core.model.RunLogScope
import com.hilex.core.model.observe
import com.hilex.core.storage.HelixStorage
import com.hilex.runtime.proot.ipc.ProotJobRecord
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** Execution success and cleanup receipt are separate: an unavailable ACK never causes command replay. */
internal class ProotResultCommitter(
    private val storage: HelixStorage,
    private val store: ProotResultStore,
    private val acknowledge: (ProotJobRecord) -> ProotJobRecord?,
) {
    fun commit(
        turnId: String,
        callId: String,
        record: ProotJobRecord,
        archive: File,
    ): Boolean {
        archive.inputStream().use { store.persist(turnId, callId, record, it) }
        val receipt =
            try {
                acknowledge(record)
            } catch (_: RemoteException) {
                null
            }
        receipt?.let {
            check(it.terminalCommit == record.terminalCommit && it.reconciledAtEpochMs != null)
        }
        val acknowledged = receipt != null
        val payload =
            buildJsonObject {
                put("jobId", record.jobId)
                put("toolCallId", callId)
                put("terminalCommit", record.terminalCommit)
                put("acknowledged", acknowledged)
            }
        runObservationSink.observe(
            RunLogScope(storage.turns.resolve(turnId).sessionId, turnId, toolCallId = callId),
            "proot.result_ack",
            payload,
            failure = !acknowledged,
        )
        return acknowledged
    }
}
