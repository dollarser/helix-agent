package com.helix.app.tool

import android.content.Context
import android.content.pm.PackageManager
import com.helix.app.deviceaccess.DeviceAccessModule
import com.helix.app.ui.PermissionFlow
import com.helix.app.ui.SystemPermissionRequest
import com.helix.core.model.ToolName
import com.helix.core.model.ToolOperationClass
import com.helix.tools.framework.Idempotency
import com.helix.tools.framework.ToolDiscoveryHints
import com.helix.tools.framework.ToolExecutorResult
import com.helix.tools.framework.ToolRegistry

internal object DevicePermissionStatusTool {
    const val NAME = "device_permission_status"

    private enum class Status(
        val wire: String,
    ) {
        GRANTED("granted"),
        NOT_GRANTED("not-granted"),
        UNSUPPORTED("unsupported"),
        UNAVAILABLE("unavailable"),
    }

    fun descriptor() =
        DevicePermissionTool.descriptor().copy(
            name = ToolName(NAME),
            description =
                "Check the current Android grant for one Helix permission without opening a prompt. " +
                    "Use accessibility, shizuku, overlay, allFiles, notifications, notificationListener, " +
                    "calendar, batteryOptimization, exactAlarm, or an installed dangerous permission such as " +
                    "android.permission.RECORD_AUDIO. allFiles checks shared-storage read/write access. " +
                    "Accessibility reports the enabled grant, independent of service connection.",
            operationClass = ToolOperationClass.READ_ONLY,
            idempotency = Idempotency.IDEMPOTENT,
            outputSchema = DevicePermissionTool.receiptSchema(Status.entries.map { it.wire }),
            discovery =
                ToolDiscoveryHints(
                    category = "device",
                    keywords = setOf("permission", "grant status", "check permission"),
                ),
        )

    fun register(
        registry: ToolRegistry,
        context: Context,
    ) = registry.register(
        descriptor(),
        executor { name ->
            if (name == "accessibility") {
                DeviceAccessModule.permissionFlow(context, name, requireAccessibilityConnection = false)
            } else {
                SystemPermissionRequest(context).resolve(name)
            }
        },
    )

    fun executor(resolve: (String) -> PermissionFlow) =
        DevicePermissionTool.executor { name, _ ->
            val flow =
                try {
                    resolve(name)
                } catch (_: SecurityException) {
                    null
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            val status =
                when (flow) {
                    null -> {
                        Status.UNAVAILABLE
                    }

                    is PermissionFlow.Runtime, is PermissionFlow.SettingsPage -> {
                        Status.NOT_GRANTED
                    }

                    is PermissionFlow.NoLaunch -> {
                        when (flow.status) {
                            PermissionRequestStatus.GRANTED -> Status.GRANTED
                            PermissionRequestStatus.UNSUPPORTED -> Status.UNSUPPORTED
                            else -> Status.UNAVAILABLE
                        }
                    }
                }
            val output = DevicePermissionTool.receipt(status.wire, flow?.recovery)
            if (status == Status.UNAVAILABLE) {
                ToolExecutorResult.FailedWithOutput(output)
            } else {
                ToolExecutorResult.Completed(output)
            }
        }
}
