package com.helix.app.runtimebridge

import androidx.test.core.app.ApplicationProvider
import com.helix.app.HelixApplication
import com.helix.app.proot.ensureInstalledRuntime
import com.helix.app.provider.InAppMcpServer
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.policy.SessionPermissionConfig
import com.helix.tools.framework.RemoteToolNames
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ScriptMcpBridgeDeviceTest {
    @Test fun quickJsCallsEnabledMcpAndObservesRevocation() = verify(Runtime.QUICKJS)

    @Test fun pythonCallsEnabledMcpAndObservesRevocation() = verify(Runtime.PYTHON)

    @Test fun nodeCallsEnabledMcpAndObservesRevocation() = verify(Runtime.NODE)

    private enum class Runtime { QUICKJS, PYTHON, NODE }

    private fun verify(runtime: Runtime) {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val container = app.appContainer
        if (runtime != Runtime.QUICKJS) ensureInstalledRuntime(app)
        val session = "script-mcp-${UUID.randomUUID()}"
        val serverId = "bridge${UUID.randomUUID().toString().take(8)}"
        val tool = RemoteToolNames.mcp(serverId, InAppMcpServer.TOOL_NAME).value
        val marker = UUID.randomUUID().toString()
        val calls = AtomicInteger()
        val settings = HostToolBridgeSettings(app)
        val previous = settings.enabled
        val now = System.currentTimeMillis()
        InAppMcpServer(readText = marker) { if (it == "tools/call") calls.incrementAndGet() }.use { server ->
            val origin = "http://127.0.0.1:${server.port}"
            val addOrigin = origin !in container.lanScopeStore.origins.value
            container.storage.sessions.create(session, "Synthetic MCP script", null, null, now)
            try {
                container.storage.turns.start(session, session, now)
                advanceBridgeTestTurn(app, session)
                container.storage.sessionPermissionConfigs.setForSession(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    now,
                )
                settings.setEnabled(true)
                server.start()
                if (addOrigin) container.lanScopeStore.add(origin)
                val mcp = container.mcpService
                mcp.registerDisabled(serverId, "$origin/mcp", null)
                try {
                    mcp.enable(runBlocking { mcp.testConnection(serverId) }, setOf(InAppMcpServer.TOOL_NAME))
                    verifyRead(app, runtime, session, tool, marker, calls)
                    mcp.disable(serverId)
                    val denied = invoke(app, runtime, session, tool, "revoked")
                    assertEquals(denied.toString(), "DENIED", denied.getValue("status").jsonPrimitive.content)
                    assertEquals("UNKNOWN_TOOL", denied.getValue("code").jsonPrimitive.content)
                    assertEquals("true", denied.getValue("sideEffectFree").jsonPrimitive.content)
                    assertEquals(1, calls.get())
                } finally {
                    mcp.delete(serverId)
                }
            } finally {
                if (addOrigin) container.lanScopeStore.remove(origin)
                settings.setEnabled(previous)
                container.storage.deleteSessionPermanently(session)
            }
        }
    }

    private fun verifyRead(
        app: HelixApplication,
        runtime: Runtime,
        session: String,
        tool: String,
        marker: String,
        calls: AtomicInteger,
    ) {
        val container = app.appContainer
        val read = invoke(app, runtime, session, tool, "enabled")
        assertEquals(read.toString(), "SUCCEEDED", read.getValue("status").jsonPrimitive.content)
        assertTrue(read.getValue("output").toString().contains(marker))
        val result =
            requireNotNull(
                container.storage.toolResults.byToolCall(read.getValue("callId").jsonPrimitive.content),
            )
        assertTrue(
            container.storage.toolResults
                .readContent(result)
                .orEmpty()
                .contains(marker),
        )
        assertEquals(1, calls.get())
    }

    private fun invoke(
        app: HelixApplication,
        runtime: Runtime,
        session: String,
        tool: String,
        phase: String,
    ) = run {
        val args =
            buildJsonObject {
                when (runtime) {
                    Runtime.QUICKJS -> {
                        put("code", "return helix.call('$tool',{case:'$phase'});")
                    }

                    Runtime.PYTHON -> {
                        put(
                            "script",
                            "python3 - <<'PY'\nimport json, helix\n" +
                                "print(json.dumps(helix.call('$tool',{'case':'$phase'})))\nPY",
                        )
                    }

                    Runtime.NODE -> {
                        put(
                            "script",
                            "node --input-type=module - <<'JS'\nimport {call} from '/tmp/helix.mjs';\n" +
                                "console.log(JSON.stringify(await call('$tool',{case:'$phase'})));\nJS",
                        )
                    }
                }
                if (runtime != Runtime.QUICKJS) put("workspace", "scope:app:")
            }
        val parent = if (runtime == Runtime.QUICKJS) "code_javascript_run" else "bash"
        val outcome =
            app.appContainer.toolExecution.dispatchToolCall(
                "$session-$phase",
                session,
                parent,
                args.toString(),
            )
        assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
        val output = Json.parseToJsonElement((outcome as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
        val key = if (runtime == Runtime.QUICKJS) "result" else "stdout"
        Json
            .parseToJsonElement(
                output
                    .getValue(key)
                    .jsonPrimitive.content
                    .trim(),
            ).jsonObject
    }
}
