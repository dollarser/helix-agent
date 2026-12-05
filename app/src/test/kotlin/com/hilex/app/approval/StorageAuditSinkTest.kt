package com.hilex.app.approval

import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.DecisionSource
import com.hilex.tools.framework.DispatchAuditEvent
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StorageAuditSinkTest {
    @Test
    fun onlySuccessfulJobObservationsSupplyRecoveryEvidence() {
        val detail = buildJsonObject { put("receipt", true) }
        val event = fullEvent().copy(jobObservation = true, executionDetail = detail)
        assertEquals(detail.toString(), StorageAuditSink.jobObservation(event))
        assertNull(StorageAuditSink.jobObservation(event.copy(code = DispatchOutcomeCode.INVALID_ARGUMENTS)))
        assertNull(StorageAuditSink.jobObservation(event.copy(jobObservation = false)))
        assertNull(StorageAuditSink.jobObservation(event.copy(executionDetail = null)))
    }

    private fun fullEvent() =
        DispatchAuditEvent(
            correlationId = "turn-1",
            turnId = "turn-1",
            sessionId = "sess-1",
            toolName = "fs.write",
            toolVersion = "2",
            code = DispatchOutcomeCode.SUCCESS,
            decisionSource = DecisionSource.USER,
            operationClass = ToolOperationClass.LOCAL_MUTATION,
            bindingHash = "a".repeat(64),
            actionFingerprint = "f".repeat(64),
            outputHash = "0".repeat(64),
            outputTruncated = true,
            startedAt = 1_000L,
            policyDecidedAt = 1_100L,
            approvalAcquiredAt = 1_200L,
            executionStartedAt = 1_300L,
            finishedAt = 1_900L,
        )
}
