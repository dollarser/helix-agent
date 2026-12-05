package com.hilex.app.chat

import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.approval.StorageAuditSink
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.tools.framework.DecisionSource
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSaveAvailabilityTest {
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

    @Test fun schemaRejectionRequiresExplicitPreExecutionFrameworkDecision() {
        val invalid = DispatchOutcomeCode.INVALID_ARGUMENTS
        assertTrue(StorageAuditSink.correctableRejection(invalid, DecisionSource.FRAMEWORK, null))
        assertFalse(StorageAuditSink.correctableRejection(invalid, DecisionSource.FRAMEWORK, 7L))
        assertFalse(StorageAuditSink.correctableRejection(invalid, DecisionSource.USER, null))
        val denied = DispatchOutcomeCode.POLICY_DENIED
        assertFalse(StorageAuditSink.correctableRejection(denied, DecisionSource.FRAMEWORK, null))
    }
}
