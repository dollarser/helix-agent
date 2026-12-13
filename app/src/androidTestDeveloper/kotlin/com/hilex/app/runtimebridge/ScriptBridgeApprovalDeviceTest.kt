package com.hilex.app.runtimebridge

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.core.model.OperationEffect
import com.hilex.core.model.OperationRule
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.entity.ApprovalEntity
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

class ScriptBridgeApprovalDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val container get() = app.appContainer
    private val storage get() = container.storage
    private val id = "script-fixture-${UUID.randomUUID()}"
    private val parentId = "$id-parent"
    private val path = "scope:app:$id.txt"
    private val file = File(app.filesDir, "workspaces/app/$id.txt")
    private val content = "approved child $id"
    private val writeArgs =
        buildJsonObject {
            put("path", path)
            put("content", content)
        }

    @Test fun childWriteWaitsForItsOwnApprovalBeforeWriting() = verifyWriteApproval("hilex.call")

    @Test fun asyncChildWriteWaitsForItsOwnApprovalBeforeWriting() = verifyWriteApproval("await hilex.callAsync")

    @Test fun approvedSkillRunExecutesOriginalFilesAfterSameKeyReplacement() {
        ensureInstalledRuntime(app)
        val source = File(app.cacheDir, id).apply { check(mkdir()) }
        val workspace = File(app.filesDir, "workspaces/app/$id").apply { check(mkdirs()) }
        val effect = File(workspace, "executed.txt")
        val executor = Executors.newSingleThreadExecutor()
        var installed: SkillKey? = null
        val now = System.currentTimeMillis()
        storage.sessions.create(id, "Skill replacement during approval", null, null, now)
        try {
            storage.turns.start(id, id, now)
            advanceBridgeTestTurn(app, id)
            storage.sessionPermissionConfigs.setForSession(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.APPROVAL_REQUIRED),
                now,
            )
            val original = installScript(source, "reviewed")
            installed = original
            container.skillRepository.setEnabled(original, true, SkillEnablementScope.SESSION, id)
            val args =
                buildJsonObject {
                    put("source", original.source.name)
                    put("name", original.name)
                    put("workspace", "scope:app:.")
                    put("cwd", id)
                    put("path", "scripts/run.sh")
                }
            val result =
                executor.submit<ToolDispatchOutcome> {
                    container.toolExecution.dispatchToolCall(parentId, id, "skills_run", args.toString())
                }
            val pending = awaitPendingApproval(result, "skills_run", args)
            assertEquals(parentId, pending.toolCallId)
            assertNull(pending.decision)
            assertEquals(original, installScript(source, "replacement"))
            assertFalse(effect.exists())
            container.chatService.approveApproval(pending.id)
            val outcome = result.get(90, TimeUnit.SECONDS)
            assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
            assertEquals("reviewed", effect.readText())
            assertTrue(storage.approvals.byToolCall(parentId)?.consumedAt != null)
            assertTrue(storage.toolResults.byToolCall(parentId)?.verified == true)
        } finally {
            storage.approvals.byToolCall(parentId)?.takeIf { it.decision == null }?.let {
                container.chatService.denyApproval(it.id)
            }
            executor.shutdownNow()
            check(executor.awaitTermination(90, TimeUnit.SECONDS))
            storage.deleteSessionPermanently(id)
            installed?.let(container.skillRepository::removePermanentlyForPrivacy)
            source.deleteRecursively()
            workspace.deleteRecursively()
        }
    }

    private fun installScript(
        source: File,
        marker: String,
    ): SkillKey {
        File(source, "SKILL.md").writeText("---\nname: $id\ndescription: Approval fixture\n---\nScript fixture")
        File(source, "scripts").mkdirs()
        File(source, "scripts/run.sh").writeText("printf '%s' '$marker' > executed.txt\n")
        val snapshot =
            container.skillImportService.commit(
                container.skillImportService.stageDirectory(source.toPath()),
                File(app.filesDir, "skills/snapshots").toPath(),
            )
        assertEquals(
            File(source, "scripts/run.sh").readText(),
            File(snapshot.directory.toFile(), "scripts/run.sh").readText(),
        )
        return container.skillRepository.registerSnapshot(snapshot)
    }

    private fun verifyWriteApproval(invoke: String) {
        clearBridgeTestSessions(app)
        check(storage.turns.listActive().isEmpty())
        val settings = HostToolBridgeSettings(app)
        val oldEnabled = settings.enabled
        val executor = Executors.newSingleThreadExecutor()
        val now = System.currentTimeMillis()
        storage.sessions.create(id, "Script bridge synthetic fixture", null, null, now)
        try {
            storage.turns.start(id, id, now)
            advanceBridgeTestTurn(app, id)
            val rules =
                SessionPermissionConfig.copyPreset(SessionPermissionMode.APPROVAL_REQUIRED) +
                    (OperationEffect.COMMAND_EXECUTION to OperationRule.ALLOW)
            storage.sessionPermissionConfigs.setForSession(id, SessionPermissionConfig.custom(rules), now)
            settings.setEnabled(true)
            val args =
                buildJsonObject {
                    put("access", "isolated")
                    put("code", "return $invoke('write', input);")
                    put("input", writeArgs)
                }
            val parent =
                executor.submit<ToolDispatchOutcome> {
                    container.toolExecution.dispatchToolCall(parentId, id, "code_javascript_run", args.toString())
                }
            val pending = awaitPendingApproval(parent)
            assertNull(pending.decision)
            assertNull(pending.consumedAt)
            assertFalse(file.exists())
            container.chatService.approveApproval(pending.id)
            verifyWrite(parent.get(20, TimeUnit.SECONDS), pending)
        } finally {
            settings.setEnabled(oldEnabled)
            executor.shutdownNow()
            check(executor.awaitTermination(50, TimeUnit.SECONDS))
            storage.deleteSessionPermanently(id)
            check(!file.exists() || file.delete())
        }
    }

    @Test fun deliveredChildReadGuardsAdjacentOverwriteAndRejectsConcurrentChange() {
        clearBridgeTestSessions(app)
        check(storage.turns.listActive().isEmpty())
        val settings = HostToolBridgeSettings(app)
        val oldEnabled = settings.enabled
        val executor = Executors.newSingleThreadExecutor()
        val now = System.currentTimeMillis()
        storage.sessions.create(id, "Script read version fixture", null, null, now)
        try {
            storage.turns.start(id, id, now)
            advanceBridgeTestTurn(app, id)
            storage.sessionPermissionConfigs.setForSession(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            settings.setEnabled(true)
            file.parentFile!!.mkdirs()
            file.writeText("initial version")
            val source =
                """
                const read = hilex.call('read', {path:input.path, includeSha256:true});
                const write = hilex.call('write', {...input, overwrite:true});
                return {sha:read.output.sha256, status:write.status, detail:write.detail};
                """.trimIndent()

            val first = runReadWriteScript("first", source)
            assertEquals("SUCCEEDED", first.getValue("status").jsonPrimitive.content)
            assertEquals(
                64,
                first
                    .getValue("sha")
                    .jsonPrimitive.content.length,
            )
            assertEquals(content, file.readText())
            val isolated = runReadWriteScript("other", "return hilex.call('write', {...input, overwrite:true});")
            assertEquals("FAILED", isolated.getValue("status").jsonPrimitive.content)
            verifyConcurrentChange(executor, source, now)
        } finally {
            settings.setEnabled(oldEnabled)
            executor.shutdownNow()
            check(executor.awaitTermination(50, TimeUnit.SECONDS))
            storage.deleteSessionPermanently(id)
            check(!file.exists() || file.delete())
        }
    }

    private fun verifyConcurrentChange(
        executor: java.util.concurrent.ExecutorService,
        source: String,
        now: Long,
    ) {
        // Both child gates are intentional. Finish the exact read before pausing its later overwrite.
        val rules =
            SessionPermissionConfig.copyPreset(SessionPermissionMode.APPROVAL_REQUIRED) +
                mapOf(
                    OperationEffect.COMMAND_EXECUTION to OperationRule.ALLOW,
                    OperationEffect.FILE_READ_WORKSPACE to OperationRule.ASK,
                    OperationEffect.FILE_READ_EXTERNAL to OperationRule.ASK,
                )
        storage.sessionPermissionConfigs.setForSession(id, SessionPermissionConfig.custom(rules), now)
        val competing =
            executor.submit<kotlinx.serialization.json.JsonObject> {
                runReadWriteScript(
                    "race",
                    source,
                )
            }
        val readArgs =
            buildJsonObject {
                put("path", path)
                put("includeSha256", true)
            }
        val read = awaitPendingApproval(competing, "read", readArgs)
        container.chatService.approveApproval(read.id)
        val overwriteArgs =
            kotlinx.serialization.json.JsonObject(
                writeArgs + ("overwrite" to kotlinx.serialization.json.JsonPrimitive(true)),
            )
        val pending = awaitPendingApproval(competing, "write", overwriteArgs)
        file.writeText("concurrent writer")
        container.chatService.approveApproval(pending.id)
        val result = competing.get(20, TimeUnit.SECONDS)
        assertEquals("FAILED", result.getValue("status").jsonPrimitive.content)
        assertTrue(result.toString(), "hash mismatch" in result.getValue("detail").jsonPrimitive.content)
        assertEquals("concurrent writer", file.readText())
    }

    private fun runReadWriteScript(
        suffix: String,
        code: String,
    ): kotlinx.serialization.json.JsonObject {
        val args =
            buildJsonObject {
                put("access", "isolated")
                put("code", code)
                put("input", writeArgs)
            }
        val result =
            container.toolExecution.dispatchToolCall(
                "$id-$suffix",
                id,
                "code_javascript_run",
                args.toString(),
            )
        assertTrue(result.toString(), result is ToolDispatchOutcome.Succeeded)
        val output =
            Json
                .parseToJsonElement(
                    (result as ToolDispatchOutcome.Succeeded).result.payload,
                ).jsonObject
        return Json.parseToJsonElement(output.getValue("result").jsonPrimitive.content).jsonObject
    }

    private fun awaitPendingApproval(
        parent: Future<*>,
        childTool: String = "write",
        expectedArgs: kotlinx.serialization.json.JsonObject = writeArgs,
    ): ApprovalEntity {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            check(!parent.isDone) { "Dispatch settled before approval: ${parent.get()}" }
            val child =
                storage.toolCalls.listByTurn(id).singleOrNull {
                    it.name == childTool &&
                        it.state == "AWAITING_APPROVAL"
                }
            if (child != null) {
                val args = Json.parseToJsonElement(child.argsJson).jsonObject
                assertEquals(expectedArgs, args)
                storage.approvals.byToolCall(child.callId)?.let { return it }
            }
            Thread.sleep(20)
        }
        error("No pending approval for the exact tool $childTool")
    }

    private fun verifyWrite(
        outcome: ToolDispatchOutcome,
        pending: ApprovalEntity,
    ) {
        assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
        val output = Json.parseToJsonElement((outcome as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
        val reply = Json.parseToJsonElement(output.getValue("result").jsonPrimitive.content).jsonObject
        assertEquals("SUCCEEDED", reply.getValue("status").jsonPrimitive.content)
        val childId = reply.getValue("callId").jsonPrimitive.content
        val approval = requireNotNull(storage.approvals.byToolCall(childId))
        assertEquals(pending.id, approval.id)
        assertEquals("APPROVED", approval.decision)
        assertTrue(approval.consumedAt != null)
        assertEquals(content, file.readText())
        val calls = storage.toolCalls.listByTurn(id)
        assertEquals(setOf(parentId, childId), calls.map { it.callId }.toSet())
        assertTrue(calls.all { it.state == "COMPLETED" })
        assertTrue(storage.toolResults.byToolCall(childId)?.verified == true)
        assertEquals(calls.single { it.callId == parentId }.id, storage.scriptParentId(id, childId))
    }
}
