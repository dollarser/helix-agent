package com.hilex.app.root

import com.hilex.app.AppContainer
import com.hilex.core.model.DispatchOutcomeCode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolAvailabilityScope
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.tools.framework.ToolOrigin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** HXA-095: real App/Room/Dispatcher/RootModule, no fake privileged port or model service. */
internal class RootDispatchProbe(
    private val container: AppContainer,
) {
    private val session = "root-device-${System.nanoTime()}"
    private val turn = "$session-turn"

    init {
        val now = System.currentTimeMillis()
        container.storage.sessions.create(session, "Root device fixture", null, null, now)
        container.storage.turns.start(turn, session, now)
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            now,
        )
    }

    fun verifyFiveToolsAndDisable() {
        val status = success("root_status", "{}")
        assertEquals("active", status.getValue("session").jsonPrimitive.content)
        assertEquals(
            "system-etc",
            status
                .getValue("scopeIds")
                .jsonArray
                .single()
                .jsonPrimitive.content,
        )
        assertFalse(status.toString().contains("/system/etc"))
        val file = success("root_file_read", """{"scopeId":"system-etc","relativePath":"hosts","maxBytes":64}""")
        assertTrue(
            file
                .getValue("windowLength")
                .jsonPrimitive.content
                .toInt() in 1..64,
        )
        assertEquals("hosts", file.getValue("relativePath").jsonPrimitive.content)
        assertEquals(
            "com.hilex.agent.pro",
            success(
                "root_package_info",
                """{"packageName":"com.hilex.agent.pro"}""",
            ).getValue("packageName").jsonPrimitive.content,
        )
        assertTrue(success("root_process_list", """{"limit":5}""").getValue("processes").jsonArray.size in 1..5)
        assertTrue(
            success("root_log_read", """{"maxLines":5,"minPriority":"I"}""").getValue("lines").jsonArray.size <= 5,
        )
        assertFalse(
            dispatch(
                "root_file_read",
                """{"scopeId":"system-etc","relativePath":"../build.prop"}""",
            ) is ToolDispatchOutcome.Succeeded,
        )
        container.sessionPermissionEdit.setToolAvailability(
            ToolOrigin.BuiltInOrigin.canonicalOf(),
            "root_process_list",
            ToolAvailabilityScope.SESSION,
            session,
            true,
            System.currentTimeMillis(),
        )
        val denied = dispatch("root_process_list", "{}")
        assertTrue(denied is ToolDispatchOutcome.Denied)
        assertEquals(DispatchOutcomeCode.TOOL_DISABLED, (denied as ToolDispatchOutcome.Denied).code)
    }

    fun verifyDisconnectedScopeCannotRead() {
        assertFalse(
            dispatch(
                "root_file_read",
                """{"scopeId":"system-etc","relativePath":"hosts"}""",
            ) is ToolDispatchOutcome.Succeeded,
        )
    }

    private fun success(
        name: String,
        args: String,
    ): JsonObject {
        val result = dispatch(name, args)
        assertTrue("$name must execute through production dispatcher: $result", result is ToolDispatchOutcome.Succeeded)
        return Json.parseToJsonElement((result as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
    }

    private fun dispatch(
        name: String,
        args: String,
    ): ToolDispatchOutcome {
        val executor = Executors.newSingleThreadExecutor()
        return try {
            executor
                .submit<ToolDispatchOutcome> {
                    container.toolExecution.dispatchToolCall("$turn-${System.nanoTime()}", turn, name, args)
                }.get(30, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }
}
