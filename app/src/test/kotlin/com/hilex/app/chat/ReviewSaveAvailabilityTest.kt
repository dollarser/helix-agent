package com.hilex.app.chat

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSaveAvailabilityTest {
    private val tool = "ui_workflow_save"
    private val failure =
        buildJsonObject {
            put("sideEffectFree", true)
            put("requiresReview", false)
        }
    private val audit =
        buildJsonObject {
            put("toolName", tool)
            put("turnId", "turn")
            put("code", "TOOL_FAILED")
            put("executionDetail", buildJsonObject { put("saveInputRejected", true) })
        }

    @Test fun nativeValidationNeedsBothExecutorAndSettlementFacts() {
        assertTrue(correctableSaveReceipt("turn", tool, audit) { failure })
        for (facts in listOf(
            null,
            JsonObject(emptyMap()),
            JsonObject(failure + ("sideEffectFree" to JsonPrimitive(false))),
            JsonObject(failure + ("requiresReview" to JsonPrimitive(true))),
        )) {
            assertFalse(correctableSaveReceipt("turn", tool, audit) { facts })
        }
        assertFalse(correctableSaveReceipt("other", tool, audit) { failure })
        assertFalse(correctableSaveReceipt("turn", tool, JsonObject(audit - "executionDetail")) { failure })
    }

    @Test fun schemaRejectionRequiresExplicitPreExecutionFrameworkAudit() {
        val rejected =
            buildJsonObject {
                put("turnId", "turn")
                put("toolName", tool)
                put("code", "INVALID_ARGUMENTS")
                put("decisionSource", "FRAMEWORK")
                put("executionStartedAt", JsonNull)
            }
        assertTrue(correctableSaveReceipt("turn", tool, rejected) { null })
        for (changed in listOf(
            JsonObject(rejected - "executionStartedAt"),
            JsonObject(rejected + ("executionStartedAt" to JsonPrimitive(7))),
            JsonObject(rejected + ("code" to JsonPrimitive("POLICY_DENIED"))),
        )) {
            assertFalse(correctableSaveReceipt("turn", tool, changed) { failure })
        }
    }
}
