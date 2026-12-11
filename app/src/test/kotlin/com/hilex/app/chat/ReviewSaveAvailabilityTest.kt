package com.hilex.app.chat

import com.hilex.app.agent.WorkflowReviewTarget
import com.hilex.app.approval.StorageAuditSink
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.storage.entity.ToolResultEntity
import com.hilex.tools.framework.DecisionSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewSaveAvailabilityTest {
    @Test fun journalRestoresOnlyConcreteFileMaintenanceTargets() {
        val path = "scope:mobile-use:org.example.app/open-list.md"
        val target = requireNotNull(WorkflowReviewTarget.create(path, setOf("edit", "files_delete")))
        val restored = requireNotNull(WorkflowReviewTarget.parse(target.kind()))
        assertTrue(restored.path == path && restored.tools == target.tools)
        val invalidPaths =
            listOf("", "/sdcard/test.md", path.replace("open-list", "../other"), path.removeSuffix(".md"))
        for (invalid in invalidPaths) {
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
        assertTrue(restored.matches("write", """{"path":"$directory/open-list.md"}"""))
        assertFalse(restored.matches("write", """{"path":"$directory/open-list.md","append":true}"""))
        assertTrue(WorkflowReviewTarget.create(directory, setOf("write", "edit")) == null)
    }

    private val directory = "scope:mobile-use:org.example.app"
    private val document = "$directory/open-list.md"
    private val initial = requireNotNull(WorkflowReviewTarget.create(directory, setOf("read")))
    private val exposed = WorkflowReviewTarget.evidenceTools
    private val readDirectory = """{"path":"$directory"}"""
    private val listing =
        """{"path":"$directory","type":"directory","offset":0,"nextOffset":2,""" +
            """"eof":true,"entries":["open-list.md","notes.txt"]}"""
    private val miss = """{"path":"$directory","offset":0,"matches":[],"truncated":false,"complete":true}"""

    private fun call(
        name: String,
        args: String,
    ) = ToolCallEntity("row", "turn", "local", name, "1", args, "hash", "COMPLETED")

    private val success = ToolResultEntity("receipt", "row", "SUCCEEDED", "ok", "ref", true)

    private fun next(
        target: WorkflowReviewTarget,
        name: String,
        args: String,
        body: String,
        tools: Set<String> = exposed,
    ) = reviewAfterCall(target, call(name, args), success, tools, true) { Json.parseToJsonElement(body).jsonObject }

    @Test fun completeDirectoryEnablesOnlyTheNextBoundedOperation() {
        val empty = listing.replace("[\"open-list.md\",\"notes.txt\"]", "[]").replace("Offset\":2", "Offset\":0")
        assertEquals(setOf("write"), next(initial, "read", readDirectory, empty)?.tools)
        assertNull(next(initial, "read", readDirectory, empty, setOf("read")))
        val target = requireNotNull(next(initial, "read", readDirectory, listing))
        assertEquals(setOf(document), target.listedDocuments)
        assertEquals(setOf("read", "glob"), target.tools)
        val text =
            """{"path":"$document","type":"file","offset":0,"eof":true,""" +
                """"text":"---\nname: open-list\ndescription: Open the list\n---\nOpen the list."}"""
        val args = """{"path":"$document"}"""
        val edit = requireNotNull(next(target, "read", args, text))
        assertEquals(document, edit.path)
        assertEquals(setOf("edit", "files_delete"), edit.tools)
        assertNull(next(target, "read", args, text.replace("true", "false")))
        assertNull(next(target, "read", args, text.replace("open-list", "other")))
        assertNull(next(target, "read", args.replace("open-list", "other"), text))
        val glob = """{"path":"$directory","pattern":"new.md"}"""
        assertEquals("$directory/new.md", next(target, "glob", glob, miss)?.path)
        assertNull(next(target, "glob", glob.replace("new", "*"), miss))
        assertNull(next(target, "glob", glob, miss.replace("[]", "[{}]")))
        assertNull(next(target, "glob", glob, miss.replace("false", "true")))
        assertEquals(
            setOf("glob"),
            next(initial, "read", readDirectory, listing.replace("open-list.md", "other.txt"))?.tools,
        )
    }

    @Test fun discoveryClosesOnUnverifiedOrInconsistentEvidence() {
        val read = call("read", readDirectory)
        for (bad in listOf(
            success.copy(toolCallId = "other"),
            success.copy(verified = false),
            success.copy(status = "FAILED"),
        )) {
            assertNull(reviewAfterCall(initial, read, bad, exposed, true) { error("not a successful receipt") })
        }
        assertNull(
            reviewAfterCall(initial, read.copy(state = "NEEDS_REVIEW"), success, exposed, true) { error("unknown") },
        )
        assertNull(reviewAfterCall(initial, read, success, exposed, true) { null })
        for (bad in listOf(
            "true" to "false",
            "Offset\":2" to "Offset\":0",
            "offset\":0" to "offset\":1",
            "open-list.md" to "../outside.md",
            "\"notes.txt\"" to "{}",
        )) {
            assertNull(next(initial, "read", readDirectory, listing.replace(bad.first, bad.second)))
        }
    }

    @Test fun onlyLastProvenUnexecutedMutationCanBeCorrected() {
        val write = requireNotNull(WorkflowReviewTarget.create(directory, setOf("write")))
        val rejected =
            call(
                "write",
                """{"path":"$document"}""",
            ).copy(state = "FAILED", executionStarted = false, correctableRejection = true)
        val receipt = success.copy(status = "FAILED", verified = false)
        val correction = requireNotNull(reviewAfterCall(write, rejected, receipt, exposed, true) { error("not used") })
        assertEquals(document, correction.path)
        assertEquals(setOf("write"), correction.tools)
        assertNull(reviewAfterCall(write, rejected, receipt, exposed, false) { error("second attempt already used") })
        for (bad in listOf(
            rejected.copy(executionStarted = null),
            rejected.copy(executionStarted = true),
            rejected.copy(correctableRejection = false),
        )) {
            assertNull(reviewAfterCall(write, bad, receipt, exposed, true) { error("not used") })
        }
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
