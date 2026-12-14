package com.hilex.app.tool

import android.content.Context
import android.content.pm.PackageManager
import com.hilex.app.deviceaccess.DeviceAccessModule
import com.hilex.app.ui.PermissionFlow
import com.hilex.app.ui.SystemPermissionRequest
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolRegistry

internal object DevicePermissionStatusTool {
    const val NAME = "hilex_permission_status"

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
        DevicePermissionTool.executor(readOnly = true) { name, _ ->
            observed(resolveSafely { resolve(name) })
        }

    fun resolveSafely(resolve: () -> PermissionFlow): PermissionFlow =
        try {
            resolve()
        } catch (_: SecurityException) {
            PermissionFlow.NoLaunch(PermissionRequestStatus.UNAVAILABLE)
        } catch (_: PackageManager.NameNotFoundException) {
            PermissionFlow.NoLaunch(PermissionRequestStatus.UNAVAILABLE)
        }

    fun observed(
        flow: PermissionFlow,
        dispatch: String? = null,
    ): ToolExecutorResult {
        val status =
            when (flow) {
                is PermissionFlow.Runtime -> {
                    Status.NOT_GRANTED
                }

                is PermissionFlow.SettingsPage -> {
                    if (flow.recovery == PermissionRecovery.DISCONNECTED) Status.GRANTED else Status.NOT_GRANTED
                }

                is PermissionFlow.NoLaunch -> {
                    when (flow.status) {
                        PermissionRequestStatus.GRANTED -> Status.GRANTED
                        PermissionRequestStatus.UNSUPPORTED -> Status.UNSUPPORTED
                        else -> Status.UNAVAILABLE
                    }
                }
            }
        val output = DevicePermissionTool.receipt(status.wire, flow.recovery, dispatch)
        return if (status == Status.UNAVAILABLE) {
            ToolExecutorResult.FailedWithOutput(output)
        } else {
            ToolExecutorResult.Completed(output)
        }
    }
}
