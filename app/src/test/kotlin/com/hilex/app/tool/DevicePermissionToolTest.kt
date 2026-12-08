package com.hilex.app.tool

import com.hilex.app.ui.PermissionFlow
import com.hilex.app.ui.PermissionRequestHost
import com.hilex.app.ui.permissionGranted
import com.hilex.app.ui.requestableRuntimeName
import com.hilex.app.ui.unsupportedPermission
import com.hilex.core.model.CancelSignal
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class DevicePermissionToolTest {
    private val call =
        ExecutableToolCall(
            "request",
            DevicePermissionTool.NAME,
            "1",
            buildJsonObject { put("permission", "accessibility") },
            ExecutionTargetType.LOCAL_ANDROID,
            Instant.MAX,
            object : CancelSignal {
                override fun isCancelled() = false
            },
        )

    private val runtime = PermissionFlow.Runtime(listOf("android.permission.RECORD_AUDIO"))

    @Test fun foregroundHandoffNeverQueuesOrReplaysAfterResume() {
        val host = PermissionRequestHost()
        val failed = host.dispatch(runtime, call) as ToolExecutorResult.FailedWithOutput
        assertEquals(
            "foreground-required",
            failed.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        var launches = 0
        val stale = host.attach { error("detached host") }
        val detach =
            host.attach {
                launches++
                PermissionRequestStatus.REQUESTED
            }
        stale()
        assertEquals(0, launches)
        val sent = host.dispatch(runtime, call) as ToolExecutorResult.Completed
        assertEquals(
            "request-launched",
            sent.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        detach()
        assertTrue(host.dispatch(runtime, call) is ToolExecutorResult.FailedWithOutput)
        assertEquals(1, launches)
    }

    @Test fun unsupportedOrAlreadyGrantedNeverOpensAnything() {
        val host = PermissionRequestHost()
        host.attach { error("must not launch") }
        val unsupported = host.dispatch(unsupportedPermission, call) as ToolExecutorResult.FailedWithOutput
        assertEquals(
            "unsupported",
            unsupported.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
        val granted = host.dispatch(permissionGranted, call) as ToolExecutorResult.Completed
        assertEquals(
            "already-granted",
            granted.output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
    }

    @Test fun cancellationAndDeadlineAreRecheckedAtTheLaunchBoundary() {
        val host = PermissionRequestHost()
        host.attach { error("must not launch") }
        val cancelled =
            call.copy(
                cancel =
                    object : CancelSignal {
                        override fun isCancelled() = true
                    },
            )
        assertEquals(ToolExecutorResult.Cancelled, host.dispatch(runtime, cancelled))
        assertEquals(ToolExecutorResult.TimedOut, host.dispatch(runtime, call.copy(deadline = Instant.EPOCH)))
        val tool = DevicePermissionTool.executor { _, _ -> error("must not resolve") }
        assertEquals(ToolExecutorResult.Cancelled, tool.execute(cancelled))
    }

    @Test fun statusReadsTheNamedGrantAgainOnEachCallWithoutAForegroundHost() {
        val flows = listOf(runtime, permissionGranted, unsupportedPermission).iterator()
        val tool =
            DevicePermissionStatusTool.executor { name ->
                assertEquals("accessibility", name)
                flows.next()
            }
        for (status in listOf("not-granted", "granted", "unsupported")) {
            val result =
                tool.execute(
                    call.copy(toolName = DevicePermissionStatusTool.NAME),
                ) as ToolExecutorResult.Completed
            assertEquals(buildJsonObject { put("status", status) }, result.output)
        }
    }

    @Test fun unavailableStatusRetainsStructuredOutputForMissingServiceOrSecurityFailure() {
        val missing =
            DevicePermissionStatusTool.executor {
                PermissionFlow.NoLaunch(
                    PermissionRequestStatus.UNAVAILABLE,
                )
            }
        val denied = DevicePermissionStatusTool.executor { throw SecurityException() }
        for (tool in listOf(missing, denied)) {
            val result =
                tool.execute(
                    call.copy(toolName = DevicePermissionStatusTool.NAME),
                ) as ToolExecutorResult.FailedWithOutput
            assertEquals(buildJsonObject { put("status", "unavailable") }, result.output)
        }
    }

    @Test fun statusChecksInputCancellationAndDeadlineBeforeResolving() {
        val tool = DevicePermissionStatusTool.executor { error("unexpected lookup") }
        val query = call.copy(toolName = DevicePermissionStatusTool.NAME)
        val cancelled =
            object : CancelSignal {
                override fun isCancelled() = true
            }
        assertEquals(ToolExecutorResult.Cancelled, tool.execute(query.copy(cancel = cancelled)))
        assertEquals(ToolExecutorResult.TimedOut, tool.execute(query.copy(deadline = Instant.EPOCH)))
        for (args in listOf(
            buildJsonObject {
            },
            buildJsonObject { put("permission", true) },
            buildJsonObject { put("permission", " ") },
        )) {
            assertTrue(tool.execute(query.copy(args = args)) is ToolExecutorResult.Failed)
        }
    }

    @Test fun runtimeNamesMustBeDeclaredPlatformPermissionsApplicableOnThisApi() {
        val audio = "android.permission.RECORD_AUDIO"
        val storage = "android.permission.WRITE_EXTERNAL_STORAGE"
        val declared = setOf(audio, storage, "moe.shizuku.manager.permission.API_V23")
        assertTrue(requestableRuntimeName(audio, declared, 36))
        assertTrue(requestableRuntimeName(storage, declared, 29))
        assertFalse(requestableRuntimeName(storage, declared, 30))
        assertFalse(requestableRuntimeName("android.permission.CAMERA", declared, 36))
        assertFalse(requestableRuntimeName("moe.shizuku.manager.permission.API_V23", declared, 36))
    }

    @Test fun descriptorUsesExternalActionAndRoutesTheOneNamedRequest() {
        assertEquals(ToolOperationClass.EXTERNAL_ACTION, DevicePermissionTool.descriptor().operationClass)
        val result =
            DevicePermissionTool
                .executor { name, original ->
                    assertEquals("accessibility", name)
                    assertEquals(call, original)
                    DevicePermissionTool.result(PermissionRequestStatus.UNAVAILABLE)
                }.execute(call)
        assertEquals(
            "unavailable",
            (result as ToolExecutorResult.FailedWithOutput)
                .output.jsonObject
                .getValue("status")
                .jsonPrimitive.content,
        )
    }
}
