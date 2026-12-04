package com.hilex.app.chat

import com.hilex.app.agent.WorkflowReviewTarget
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSaveAvailabilityTest {
    private val tool = "write"

    @Test fun journalRestoresOnlyConcreteFileMaintenanceTargets() {
        val path = "scope:mobile-use:org.example.app/打开列表.md"
        val target = requireNotNull(WorkflowReviewTarget.create(path, setOf("edit", "files_delete")))
        val restored = requireNotNull(WorkflowReviewTarget.parse(target.kind()))
        assertTrue(restored.path == path && restored.tools == target.tools)
        for (invalid in listOf("", "/sdcard/test.md", path.replace("打开列表", "../other"), path.removeSuffix(".md"))) {
            assertTrue(WorkflowReviewTarget.create(invalid, setOf("write")) == null)
        }
        assertTrue(WorkflowReviewTarget.parse(target.kind().replace("mobile-use", "other")) == null)
        assertTrue(WorkflowReviewTarget.parse(target.kind().replace("files_delete", "bash")) == null)
    }

    @Test fun journalRestoresPackageDirectoryOnlyForCreate() {
        val directory = "scope:mobile-use:org.example.app"
        val target = requireNotNull(WorkflowReviewTarget.create(directory, setOf("write")))
        val restored = requireNotNull(WorkflowReviewTarget.parse(target.kind()))
        assertTrue(restored.path == directory && restored.tools == setOf("write"))
        assertTrue(restored.matches("write", """{"path":"$directory/打开列表.md"}"""))
        assertFalse(restored.matches("write", """{"path":"$directory/打开列表.md","append":true}"""))
        assertTrue(WorkflowReviewTarget.create(directory, setOf("write", "edit")) == null)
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
        assertTrue(correctableSaveReceipt("turn", tool, rejected))
        assertFalse(correctableSaveReceipt("other", tool, rejected))
        assertFalse(correctableSaveReceipt("turn", "edit", rejected))
        for (changed in listOf(
            JsonObject(rejected + ("code" to JsonPrimitive("TOOL_FAILED"))),
            JsonObject(rejected - "executionStartedAt"),
            JsonObject(rejected + ("executionStartedAt" to JsonPrimitive(7))),
            JsonObject(rejected + ("code" to JsonPrimitive("POLICY_DENIED"))),
        )) {
            assertFalse(correctableSaveReceipt("turn", tool, changed))
        }
    }
}
