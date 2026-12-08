package com.hilex.core.storage.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class PortableRestoreLifecycleTest {
    private fun row(text: String) = Json.parseToJsonElement(text) as JsonObject

    @Test fun restoredDelegationKeepsItsOriginButCannotResumeAsUserInput() {
        val input =
            row(
                """{"inputOrigin":"MODEL_DELEGATION","delegationSourceSessionId":"source","delegationSourceTurnId":"turn",
                   "delegationSourceCallId":"call","delegationRequestKey":"request",
                   "delegationGrantRevision":2,"state":"PENDING"}""",
            )
        validatePortableInputOrigin(input)
        val restored = PortableRestoreLifecycle.apply("session_inputs", input, emptySet(), emptySet(), 20)
        assertEquals(input - "state", restored - setOf("state", "blockedReason"))
        assertEquals("NEEDS_ATTENTION", restored.getValue("state").jsonPrimitive.content)
        listOf(
            """{"inputOrigin":"USER"}""",
            """{"delegationGrantRevision":0}""",
            """{"delegationSourceTurnId":null}""",
        ).forEach {
            assertThrows(
                IllegalArgumentException::class.java,
            ) { validatePortableInputOrigin(JsonObject(input + row(it))) }
        }
    }

    @Test fun restoredInputKeepsItsSpentRecoveryAttemptWithoutRequeueing() {
        val resumed = row("""{"state":"PENDING","revision":4,"recoveryClaimRevision":3,"recoveryResumedAt":7}""")
        val restored = PortableRestoreLifecycle.apply("session_inputs", resumed, emptySet(), emptySet(), 20)
        assertEquals("NEEDS_ATTENTION", restored.getValue("state").jsonPrimitive.content)
        assertEquals("RESTORE_INTERRUPTED", restored.getValue("blockedReason").jsonPrimitive.content)
        assertEquals(resumed.getValue("recoveryClaimRevision"), restored.getValue("recoveryClaimRevision"))
        assertEquals(resumed.getValue("recoveryResumedAt"), restored.getValue("recoveryResumedAt"))
    }

    @Test fun importedHistoryCannotAssertNativeScreenshotRegistration() {
        val capture = row("""{"artifactId":"a","purpose":"SCREEN_CAPTURE"}""")
        val ordinary = row("""{"artifactId":"a","purpose":"TOOL_OBSERVATION"}""")
        val restored = PortableRestoreLifecycle.apply("message_attachments", capture, emptySet(), emptySet(), 20)
        assertEquals(ordinary, restored)
    }

    @Test fun interruptedModelCallSettlesInThePersistedFieldWithoutChangingCompletedHistory() {
        val running = row("""{"state":"RUNNING","createdAt":30,"settledAt":null,"requestId":"original"}""")
        val restored = PortableRestoreLifecycle.apply("model_calls", running, emptySet(), emptySet(), 20)
        assertEquals(running.keys, restored.keys)
        assertEquals("INTERRUPTED", restored.getValue("state").jsonPrimitive.content)
        assertEquals("30", restored.getValue("settledAt").toString())
        assertEquals("original", restored.getValue("requestId").jsonPrimitive.content)
        val completed = row("""{"state":"COMPLETED","createdAt":10,"settledAt":12}""")
        assertEquals(completed, PortableRestoreLifecycle.apply("model_calls", completed, emptySet(), emptySet(), 90))
    }

    @Test fun unfinishedEffectsRequireReviewWhileUnstartedCallsNeverReplay() {
        val running = row("""{"id":"t","state":"RUNNING","startedAt":10,"endedAt":null}""")
        val review = PortableRestoreLifecycle.apply("turns", running, setOf("t"), emptySet(), 20)
        assertEquals("NEEDS_REVIEW", review.getValue("state").jsonPrimitive.content)
        assertEquals("null", review.getValue("endedAt").toString())
        val stopped = PortableRestoreLifecycle.apply("turns", running, emptySet(), emptySet(), 20)
        assertEquals("INTERRUPTED", stopped.getValue("state").jsonPrimitive.content)
        assertEquals("20", stopped.getValue("endedAt").toString())
        listOf("PENDING", "AWAITING_APPROVAL", "RUNNING", "DENIED", "INTERRUPTED").forEach { state ->
            val restored =
                PortableRestoreLifecycle.apply(
                    "tool_calls",
                    row("""{"state":"$state"}"""),
                    emptySet(),
                    emptySet(),
                    20,
                )
            val expected =
                when (state) {
                    "PENDING", "AWAITING_APPROVAL" -> "CANCELLED"
                    "RUNNING" -> "NEEDS_REVIEW"
                    else -> state
                }
            assertEquals(expected, restored.getValue("state").jsonPrimitive.content)
        }
    }

    @Test fun terminalTurnCannotOfferTheSourceDevicesPendingHandoff() {
        val terminal = row("""{"state":"COMPLETED","humanHandoffState":null,"humanHandoffAt":null}""")
        val request = row("""{"humanHandoffState":"REQUESTED","humanHandoffAt":7}""")
        val pending = JsonObject(terminal + request)
        val restored = PortableRestoreLifecycle.apply("turns", pending, emptySet(), emptySet(), 10)
        assertEquals(terminal, restored)
        for (state in listOf("SUBMITTED", "FINISHED", "CANCELLED")) {
            val history = JsonObject(terminal + row("""{"humanHandoffState":"$state","humanHandoffAt":7}"""))
            assertEquals(history, PortableRestoreLifecycle.apply("turns", history, emptySet(), emptySet(), 10))
        }
    }

    @Test fun settledHistoryStaysSettledAndLiveAuthorityDoesNotTransfer() {
        val completed = row("""{"id":"t","state":"COMPLETED","startedAt":10,"endedAt":12}""")
        assertEquals(completed, PortableRestoreLifecycle.apply("turns", completed, emptySet(), emptySet(), 90))
        val review = row("""{"toolCallId":"c","decision":"CONFIRMED","reviewedAt":15}""")
        assertEquals(review, PortableRestoreLifecycle.apply("tool_call_reviews", review, emptySet(), emptySet(), 90))
        val goal = row("""{"id":"g","state":"RUNNING","currentWakeMillis":100}""")
        assertEquals(
            "PAUSED",
            PortableRestoreLifecycle
                .apply("goals", goal, emptySet(), emptySet(), 90)
                .getValue("state")
                .jsonPrimitive.content,
        )
        assertEquals(
            "BLOCKED",
            PortableRestoreLifecycle
                .apply("goals", goal, emptySet(), setOf("g"), 90)
                .getValue("state")
                .jsonPrimitive.content,
        )
        val plan = row("""{"state":"APPROVED","approvedSnapshot":"old authority"}""")
        val restored = PortableRestoreLifecycle.apply("plans", plan, emptySet(), emptySet(), 90)
        assertEquals("READY", restored.getValue("state").jsonPrimitive.content)
        assertEquals("null", restored.getValue("approvedSnapshot").toString())
    }
}
