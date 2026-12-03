package com.hilex.app.chat

import com.helix.core.storage.entity.MessageEntity
import com.helix.feature.conversation.application.ForkPrefixException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SessionForkPlanTest {
    private val call = MessageEntity("call", "session", null, "ASSISTANT", "TOOL_CALLS", null, 1)

    @Test fun incompleteToolBatchRequiresAnEarlierCompleteMessage() {
        val pending = """[{"id":"c","name":"read","arguments":"{}"}]"""
        assertThrows(ForkPrefixException::class.java) {
            SessionForkPlan.completeBoundary(listOf(call), {}) { pending }
        }
        val earlier = call.copy(id = "answer", kind = "TEXT", sequence = 0)
        assertEquals(
            earlier.sequence,
            SessionForkPlan.completeBoundary(listOf(earlier, call), {}) { if (it == earlier) "answer" else pending },
        )
    }

    @Test fun failedBodyReadDoesNotDiagnoseAnIncompletePrefix() {
        val failure = IllegalArgumentException("content store failed to read the body")
        val caught =
            assertThrows(IllegalArgumentException::class.java) {
                SessionForkPlan.completeBoundary(listOf(call), {}) { throw failure }
            }
        assertSame(failure, caught)
    }
}
