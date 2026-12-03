package com.hilex.app.runtimebridge

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.helix.core.model.OperationEffect
import com.helix.core.model.OperationRule
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.policy.SessionPermissionConfig
import com.helix.core.storage.entity.ApprovalEntity
import com.hilex.app.HelixApplication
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

    @Test fun childWriteWaitsForItsOwnApprovalBeforeWriting() = verifyWriteApproval("helix.call")

    @Test fun asyncChildWriteWaitsForItsOwnApprovalBeforeWriting() = verifyWriteApproval("await helix.callAsync")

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
            val pending = awaitChildApproval(parent)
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
                const read = helix.call('read', {path:input.path, includeSha256:true});
                const write = helix.call('write', {...input, overwrite:true});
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
            val isolated = runReadWriteScript("other", "return helix.call('write', {...input, overwrite:true});")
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
        val read = awaitChildApproval(competing, "read", readArgs)
        container.chatService.approveApproval(read.id)
        val overwriteArgs =
            kotlinx.serialization.json.JsonObject(
                writeArgs + ("overwrite" to kotlinx.serialization.json.JsonPrimitive(true)),
            )
        val pending = awaitChildApproval(competing, "write", overwriteArgs)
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

    private fun awaitChildApproval(
        parent: Future<*>,
        childTool: String = "write",
        expectedArgs: kotlinx.serialization.json.JsonObject = writeArgs,
    ): ApprovalEntity {
        val deadline = SystemClock.elapsedRealtime() + 15_000
        while (SystemClock.elapsedRealtime() < deadline) {
            check(!parent.isDone) { "Parent settled before child approval: ${parent.get()}" }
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
        error("No pending approval for the exact child $childTool")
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
        val link = storage.auditEvents.listByCorrelation(childId).single { it.type == "script.bridge.call" }
        val facts = Json.parseToJsonElement(link.redactedPayload).jsonObject
        assertEquals(parentId, facts.getValue("parentToolCallId").jsonPrimitive.content)
        assertEquals(id, facts.getValue("turnId").jsonPrimitive.content)
    }
}
