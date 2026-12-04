package com.hilex.app.runtimebridge

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.eval.WorkflowIsolationFixture
import com.hilex.app.eval.deselectMobileUseForTest
import com.hilex.app.eval.selectMobileUseForTest
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MobileUseScriptBridgeDeviceTest {
    private val app = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer
    private val id = UUID.randomUUID().toString()
    private val target = "${app.packageName}.test"
    private val goal = "查找 $id"
    private val tool = "read"
    private val path = "scope:mobile-use:$target/$goal.md"

    @Test fun lookupThroughEveryRuntimeHonorsPluginSelection() {
        ensureInstalledRuntime(app)
        val settings = HostToolBridgeSettings(app)
        val enabled = settings.enabled
        val now = System.currentTimeMillis()
        c.storage.sessions.create(id, "Plugin bridge test", null, null, now)
        val backend =
            com.hilex.app.eval
                .OwnedAccessibilityBackend(app)
        try {
            kotlinx.coroutines.runBlocking { backend.connect() }
            settings.setEnabled(true)
            c.storage.turns.start(id, id, now)
            advanceBridgeTestTurn(app, id)
            c.storage.sessionPermissionConfigs.setForSession(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                now,
            )
            WorkflowIsolationFixture(app, target, goal).use { fixture ->
                val entry = fixture.prepare(JSONObject())
                check(selectMobileUseForTest(id, setOf(target), false))
                val runtimes = listOf("QuickJS", "Python", "Node")
                runtimes.forEach { runtime ->
                    val reply = call(runtime)
                    assertEquals(reply.toString(), "SUCCEEDED", reply.getString("status"))
                    val output = reply.getJSONObject("output")
                    assertEquals(path, output.getString("path"))
                    assertEquals(entry.markdown, output.getString("text"))
                }
                deselectMobileUseForTest(id)
                runtimes.forEach { runtime ->
                    val reply = call(runtime)
                    assertTrue(reply.toString(), reply.getString("status") in setOf("DENIED", "FAILED"))
                    assertTrue(!reply.has("output") || entry.markdown !in reply.toString())
                }
            }
        } finally {
            deselectMobileUseForTest(id)
            c.storage.deleteSessionPermanently(id)
            settings.setEnabled(enabled)
            backend.close()
        }
    }

    private fun call(runtime: String): JSONObject {
        val parentId = UUID.randomUUID().toString()
        val input = JSONObject().put("path", path)
        val args = JSONObject()
        val parent =
            if (runtime == "QuickJS") {
                args.put("code", "return helix.call('$tool',input);").put("input", input)
                "code_javascript_run"
            } else {
                val script =
                    if (runtime == "Python") {
                        "python3 -c 'import helix,json,sys\n" +
                            "print(json.dumps(helix.call(\"$tool\", json.load(sys.stdin))))' <<'JSON'\n$input\nJSON"
                    } else {
                        "node --input-type=module - <<'JS'\nimport {call} from '/tmp/helix.mjs';\n" +
                            "console.log(JSON.stringify(await call('$tool',$input)));\nJS"
                    }
                args.put("script", script).put("workspace", "scope:app:")
                "bash"
            }
        val result = c.toolExecution.dispatchToolCall(parentId, id, parent, args.toString())
        check(result is ToolDispatchOutcome.Succeeded) { "$runtime: $result" }
        val output = JSONObject(result.result.payload)
        val reply = JSONObject(output.getString(if (runtime == "QuickJS") "result" else "stdout"))
        val childId = reply.getString("callId")
        val child =
            c.storage.toolCalls
                .listByTurn(id)
                .single { it.callId == childId }
        assertEquals(runtime, tool, child.name)
        assertEquals(runtime, path, JSONObject(child.argsJson).getString("path"))
        val audit =
            c.storage.auditEvents
                .listByCorrelation(childId)
                .single { it.type == "script.bridge.call" }
        assertEquals(parentId, JSONObject(audit.redactedPayload).getString("parentToolCallId"))
        android.util.Log.i(
            "PluginBridgeProbe",
            "$runtime $tool ${reply.getString(
                "status",
            )} ${reply.optString("code")} ${reply.optString("detail")} parent=$parentId child=$childId",
        )
        return reply
    }
}
