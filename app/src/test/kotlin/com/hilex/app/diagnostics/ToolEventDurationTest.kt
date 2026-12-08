package com.hilex.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolEventDurationTest {
    @Test fun readsOnlyTheIntervalOwnedByEachProducerEvent() {
        val body = """{"queueMs":11,"approvalWaitMs":0,"durationMs":289,"policyMs":23,"totalMs":450}"""
        assertEquals(11L, duration("tool.dispatch_started", body))
        assertEquals(0L, duration("tool.authorization_decided", body))
        assertEquals(289L, duration("tool.execution_finished", body))
        assertNull(duration("tool.dispatch_finished", body))
        assertNull(duration("tool.policy_decided", body))
        assertNull(duration("model.attempt_finished", body))
    }

    @Test fun missingWrongOrInvalidMeasurementsAreNeverShownAsZero() {
        for (body in listOf(
            "{}",
            "null",
            "{",
            "[]",
            """{"queueMs":12}""",
            """{"durationMs":-1}""",
            """{"durationMs":"5"}""",
            """{"durationMs":1.5}""",
            """{"durationMs":null}""",
        )) {
            assertNull(duration("tool.execution_finished", body))
        }
    }

    private fun duration(
        event: String,
        body: String,
    ) = DiagnosticRecord("instance", 1, null, DiagnosticKind.LOG, event, 100, body, 1, DiagnosticContext())
        .measuredToolDurationMs()
}
