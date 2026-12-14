package com.hilex.app.deviceaccess

import android.content.Intent
import com.hilex.app.tool.DevicePermissionStatusTool
import com.hilex.app.tool.DevicePermissionTool
import com.hilex.app.tool.PermissionRequestStatus
import com.hilex.app.ui.PermissionFlow
import com.hilex.app.ui.PermissionRequestHost
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.tools.deviceaccess.ShizukuGrant
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ShizukuPermissionToolsTest {
    @Test fun confirmedDenialIsRequestable() = checkTools(ShizukuGrant.DENIED, "not-granted", "not-granted")

    @Test fun grantedSkipsRequest() = checkTools(ShizukuGrant.GRANTED, "granted", "already-granted")

    @Test fun unreadableFailsBothToolsWithoutLaunch() {
        for ((grant, reason) in mapOf(
            ShizukuGrant.NO_BINDER to "shizuku-binder-absent",
            ShizukuGrant.OLD_SERVICE to "shizuku-service-too-old",
            ShizukuGrant.BINDER_CHANGED to "shizuku-binder-changed",
            ShizukuGrant.UNREADABLE to "shizuku-grant-unreadable",
        )) {
            checkTools(grant, "unavailable", "unavailable", reason)
        }
    }

    private fun checkTools(
        grant: ShizukuGrant,
        queryStatus: String,
        requestStatus: String,
        reason: String? = null,
    ) {
        var callback: (() -> Unit)? = null

        fun resolve(name: String): PermissionFlow {
            assertEquals("shizuku", name)
            val flow = DeviceAccessModule.shizukuPermissionFlow(grant) { Intent() }
            return if (flow is PermissionFlow.SettingsPage) {
                flow.copy(observePermission = { _, complete ->
                    callback = complete
                    val remove = { callback = null }
                    remove
                })
            } else {
                flow
            }
        }
        val host = PermissionRequestHost()
        var launches = 0
        host.attach { flow, _ ->
            assertTrue(flow is PermissionFlow.SettingsPage)
            requireNotNull(callback).invoke()
            launches++
            PermissionRequestStatus.REQUESTED
        }
        val query = DevicePermissionStatusTool.executor(::resolve)
        val request =
            DevicePermissionTool.executor { name, call -> host.dispatch(resolve(name), call) { resolve(name) } }
        assertOutcome(reason, queryStatus, query.execute(call(DevicePermissionStatusTool.NAME)))
        assertEquals(0, launches)
        val result = request.execute(call(DevicePermissionTool.NAME))
        assertOutcome(reason, requestStatus, result, grant == ShizukuGrant.DENIED)
        assertEquals(null, callback)
        assertEquals(if (grant == ShizukuGrant.DENIED) 1 else 0, launches)
    }

    private fun assertOutcome(
        reason: String?,
        status: String,
        result: ToolExecutorResult,
        launched: Boolean = false,
    ) {
        val output =
            buildJsonObject {
                put("status", status)
                if (launched) put("dispatch", "request-launched")
            }
        if (reason != null) {
            val failure = (result as ToolExecutorResult.FailedWithOutput).output.jsonObject
            assertEquals(status, failure.getValue("status").jsonPrimitive.content)
            assertEquals(reason, failure.getValue("reason").jsonPrimitive.content)
            val action = failure.getValue("userAction").jsonPrimitive.content
            assertTrue(action.isNotBlank())
            if (reason == "shizuku-binder-absent") assertTrue(action.contains("Open Shizuku"))
        } else {
            assertEquals(output, (result as ToolExecutorResult.Completed).output)
        }
    }

    private fun call(tool: String) =
        ExecutableToolCall(
            "shizuku-test",
            tool,
            "1",
            buildJsonObject { put("permission", "shizuku") },
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.MAX,
            object : CancelSignal {
                override fun isCancelled() = false
            },
        )
}
