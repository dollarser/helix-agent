package com.hilex.app.chat

import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.entity.JobObservationEntity
import com.hilex.tools.framework.JobObservation
import com.hilex.tools.framework.JobObservationEvidence
import kotlinx.serialization.json.JsonObject

/** Session-owned observations deduplicated across repeated polling. */
internal class JobObservationJournal(
    private val storage: HelixStorage,
) {
    fun record(observation: JobObservation) {
        val payload = JobObservationEvidence.encode(observation)
        val stable = JsonObject(payload.filterKeys { it != "observedAtMillis" }).toString()
        val id = "job-observed-" + FileContentStore.sha256Hex(stable.toByteArray())
        storage.jobObservations.record(
            JobObservationEntity(id = id, sessionId = observation.binding.sessionId, payload = payload.toString()),
        )
    }
}
