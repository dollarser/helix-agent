package com.hilex.app.runtimebridge

import androidx.test.core.app.ApplicationProvider
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.policy.SessionPermissionConfig
import com.helix.runtime.quickjs.JsNativeAccessSettings
import com.hilex.app.HelixApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AsyncJavascriptDeviceTest {
    @Test fun isolatedScriptAwaitsAuditedChildren() = verify("isolated")

    @Test fun nativeScriptAwaitsAuditedChildren() = verify("native")

    @Test fun pendingRootTimesOutAfterAnAuditedWrite() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val container = app.appContainer
        val storage = container.storage
        val id = "async-timeout-${UUID.randomUUID()}"
        val file = java.io.File(app.filesDir, "workspaces/app/$id.txt")
        val bridge = HostToolBridgeSettings(app)
        val enabled = bridge.enabled
        val now = System.currentTimeMillis()
        storage.sessions.create(id, "Async timeout", null, null, now)
        try {
            storage.turns.start(id, id, now)
            advanceBridgeTestTurn(app, id)
            storage.sessionPermissionConfigs.setForSession(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            bridge.setEnabled(true)
            val args =
                buildJsonObject {
                    put("access", "isolated")
                    put("input", "scope:app:$id.txt")
                    put(
                        "code",
                        "await helix.callAsync('write',{path:input,content:'written'}); await new Promise(() => {});",
                    )
                }
            val result =
                container.toolExecution.dispatchToolCall("$id-parent", id, "code_javascript_run", args.toString())
            assertTrue(result.toString(), result is ToolDispatchOutcome.ExecutionFailed)
            val calls = storage.toolCalls.listByTurn(id)
            assertEquals("COMPLETED", calls.single { it.name == "write" }.state)
            assertEquals("written", file.readText())
            val audit =
                storage.auditEvents.recent(200).single {
                    it.correlationId == "$id-parent" && "executionDetail" in it.redactedPayload
                }
            val payload = Json.parseToJsonElement(audit.redactedPayload).jsonObject
            val detail = payload.getValue("executionDetail").jsonObject
            assertEquals("TIMEOUT", detail.getValue("status").jsonPrimitive.content)
        } finally {
            bridge.setEnabled(enabled)
            storage.deleteSessionPermanently(id)
            check(!file.exists() || file.delete())
        }
    }

    private fun verify(access: String) {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val container = app.appContainer
        val storage = container.storage
        val bridge = HostToolBridgeSettings(app)
        val native = JsNativeAccessSettings(app)
        val bridgeEnabled = bridge.enabled
        val nativeEnabled = native.enabled
        val id = "async-js-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        storage.sessions.create(id, "Async JavaScript", null, null, now)
        try {
            storage.turns.start(id, id, now)
            advanceBridgeTestTurn(app, id)
            storage.sessionPermissionConfigs.setForSession(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            bridge.setEnabled(true)
            if (access == "native") native.setEnabled(true)
            val args =
                buildJsonObject {
                    put("access", access)
                    put(
                        "code",
                        """
                        const results = await Promise.all([0, 1].map(async index => {
                          const reply = await helix.callAsync('time_now', {});
                          return [index, reply.status];
                        }));
                        try { await Promise.reject('expected'); } catch (e) { results.push(e); }
                        return Promise.resolve(results);
                        """.trimIndent(),
                    )
                }
            val result =
                container.toolExecution.dispatchToolCall(
                    "$id-parent",
                    id,
                    "code_javascript_run",
                    args.toString(),
                )
            assertTrue(result.toString(), result is ToolDispatchOutcome.Succeeded)
            val payload = Json.parseToJsonElement((result as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
            assertEquals(
                "[[0,\"SUCCEEDED\"],[1,\"SUCCEEDED\"],\"expected\"]",
                payload.getValue("result").jsonPrimitive.content,
            )
            val children = storage.toolCalls.listByTurn(id).filter { it.name == "time_now" }
            assertEquals(2, children.map { it.callId }.distinct().size)
            assertTrue(children.all { it.state == "COMPLETED" })
        } finally {
            bridge.setEnabled(bridgeEnabled)
            native.setEnabled(nativeEnabled)
            storage.deleteSessionPermanently(id)
        }
    }
}
