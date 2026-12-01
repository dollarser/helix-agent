package com.helix.app.runtimebridge

import androidx.test.core.app.ApplicationProvider
import com.helix.app.HelixApplication
import com.helix.core.model.ExecutionTargetType
import com.helix.core.model.NoCancellation
import com.helix.core.model.SafetyProfile
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.ToolDispatchOutcome
import com.helix.core.policy.SessionPermissionConfig
import com.helix.runtime.quickjs.JsExecuteParams
import com.helix.runtime.quickjs.JsExecutionClient
import com.helix.runtime.quickjs.JsExecutionStatus
import com.helix.tools.framework.ExecutableToolCall
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Synthetic read-only child calls through production gateway; never contacts an external account. */
class ScriptToolBridgeDeviceTest {
    @Test fun isolatedJavascriptDelegatesAndPersistsChildrenWithoutNativeAccess() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val container = app.appContainer
        val storage = container.storage
        clearBridgeTestSessions(app)
        check(storage.turns.listActive().isEmpty())
        val settings = HostToolBridgeSettings(app)
        val oldEnabled = settings.enabled

        val id = "script-fixture-${UUID.randomUUID()}"
        val now = System.currentTimeMillis()
        storage.sessions.create(id, "Script bridge synthetic fixture", null, null, now)
        storage.turns.start(id, id, now)
        advanceBridgeTestTurn(app, id)
        storage.sessionPermissionConfigs.setForSession(
            id,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            now,
        )
        try {
            check(container.profileStore.profile == SafetyProfile.ADVANCED)
            settings.setEnabled(true)
            val result =
                container.toolExecution.dispatchToolCall(
                    "$id-parent",
                    id,
                    "code_javascript_run",
                    buildJsonObject {
                        put("access", "isolated")
                        put(
                            "code",
                            """
                            const refused = helix.call('time_now', {oversized: '界'.repeat(90000)});
                            const child = helix.call('time_now', {});
                            return {refused, child, native: typeof native};
                            """.trimIndent(),
                        )
                    }.toString(),
                )
            val output = succeeded(result)
            val body = Json.parseToJsonElement(output.getValue("result").jsonPrimitive.content).jsonObject
            val refused = body.getValue("refused").jsonObject
            assertEquals("REFUSED", refused.getValue("status").jsonPrimitive.content)
            assertEquals("BRIDGE_REQUEST_TOO_LARGE", refused.getValue("code").jsonPrimitive.content)
            assertEquals(Json.parseToJsonElement("true"), refused.getValue("sideEffectFree"))
            assertEquals("undefined", body.getValue("native").jsonPrimitive.content)
            val child = body.getValue("child").jsonObject
            assertEquals("SUCCEEDED", child.getValue("status").jsonPrimitive.content)
            val calls = storage.toolCalls.listByTurn(id)
            assertEquals(2, calls.size)
            assertTrue(calls.all { it.state == "COMPLETED" })
            assertTrue(calls.any { it.name == "time_now" && it.callId.startsWith("script-") })
            settings.setEnabled(false)
            verifyDisabled(app, id)
        } finally {
            settings.setEnabled(oldEnabled)
            storage.deleteSessionPermanently(id)
        }
    }

    private fun verifyDisabled(
        app: HelixApplication,
        id: String,
    ) {
        fun run(
            suffix: String,
            source: String,
        ): String {
            val outcome =
                app.appContainer.toolExecution.dispatchToolCall(
                    "$id-$suffix",
                    id,
                    "code_javascript_run",
                    buildJsonObject {
                        put("code", source)
                        put("access", "isolated")
                    }.toString(),
                )
            return succeeded(outcome).getValue("result").jsonPrimitive.content
        }
        assertEquals("42", run("compute", "return 6 * 7;"))
        val refusal = Json.parseToJsonElement(run("off", "return helix.call('time_now',{});")).jsonObject
        assertEquals("REFUSED", refusal.getValue("status").jsonPrimitive.content)
        assertEquals("HOST_TOOL_BRIDGE_UNAVAILABLE", refusal.getValue("code").jsonPrimitive.content)
        assertEquals("true", refusal.getValue("sideEffectFree").jsonPrimitive.content)
        assertEquals(
            1,
            app.appContainer.storage.toolCalls
                .listByTurn(id)
                .count { it.name == "time_now" },
        )
    }

    @Test fun reEnablingDelegationDoesNotReviveRunningJavascriptCallback() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val settings = HostToolBridgeSettings(app)
        val oldEnabled = settings.enabled
        try {
            settings.setEnabled(true)
            val revision = settings.revision
            val attempts = AtomicInteger()
            val id = UUID.randomUUID().toString()
            val parent =
                ExecutableToolCall(
                    id,
                    "code_javascript_run",
                    "1",
                    buildJsonObject {},
                    ExecutionTargetType.LOCAL_QUICKJS,
                    Instant.now().plusSeconds(30),
                    NoCancellation,
                )
            ScriptBridgeSession(parent, { settings.allows(revision) }, { _, _, _, _, cancel ->
                attempts.incrementAndGet()
                settings.setEnabled(false)
                settings.setEnabled(true)
                check(cancel.isCancelled())
                ToolDispatchOutcome.Cancelled
            }, { _, _, _ -> false }, { false }).use { lease ->
                val code = "return {first:helix.call('time_now').status, next:helix.call('time_now').code};"
                val result = JsExecutionClient(app).execute(JsExecuteParams(id, code, toolBridge = lease))
                assertEquals(result.detail, JsExecutionStatus.SUCCESS, result.status)
                val body = Json.parseToJsonElement(result.outputUtf8.decodeToString()).jsonObject
                assertEquals("CANCELLED", body.getValue("first").jsonPrimitive.content)
                assertEquals("HOST_TOOL_BRIDGE_UNAVAILABLE", body.getValue("next").jsonPrimitive.content)
                assertEquals(1, attempts.get())
            }
        } finally {
            settings.setEnabled(oldEnabled)
        }
    }

    private fun succeeded(outcome: ToolDispatchOutcome): JsonObject {
        assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
        return Json.parseToJsonElement((outcome as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
    }
}
