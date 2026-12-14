package com.hilex.app.tool

import android.content.Context
import com.hilex.app.ui.requestSystemPermission
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDeadlineEffects
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

internal enum class PermissionRequestStatus(
    val wire: String,
) {
    REQUESTED("request-launched"),
    GRANTED("already-granted"),
    UNSUPPORTED("unsupported"),
    UNAVAILABLE("unavailable"),
    BACKGROUND("foreground-required"),
    BUSY("request-in-progress"),
}

internal enum class PermissionRecovery(
    val reason: String,
    val userAction: String,
) {
    NO_BINDER("shizuku-binder-absent", "Open Shizuku from Helix system permissions and check its service."),
    OLD_SERVICE("shizuku-service-too-old", "Update the Shizuku service to API 13 or newer."),
    BINDER_CHANGED("shizuku-binder-changed", "Wait for Shizuku to reconnect, then check permission status."),
    UNREADABLE("shizuku-grant-unreadable", "Check the service in Shizuku, then check permission status again."),
    DISABLED("accessibility-disabled", "Enable the requested Helix service in Android accessibility settings."),
    DISCONNECTED("accessibility-enabled-not-connected", "Reconnect Helix in Android accessibility settings."),
}

internal object DevicePermissionTool {
    const val NAME = "hilex_request_permission"

    fun descriptor() =
        ToolDescriptor(
            version = ToolVersion(1),
            operationClass = ToolOperationClass.EXTERNAL_ACTION,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            name = ToolName(NAME),
            description =
                "Request one Android permission for Helix: accessibility, shizuku, overlay, allFiles, " +
                    "notifications, notificationListener, calendar, batteryOptimization, " +
                    "exactAlarm, or an installed " +
                    "android.permission.* dangerous permission. allFiles requests " +
                    "shared-storage read/write access. " +
                    "An existing grant returns immediately. Otherwise visible Helix is required. Waits for " +
                    "the user's return or permission callback and rechecks the grant. Dispatch alone is not " +
                    "a grant. Never click grant or change settings. If interrupted, check hilex_permission_status. " +
                    "Retry only on a new explicit user request. Root, ADB, app visibility and file-location " +
                    "scopes are not Android permission prompts. Use this tool directly for an " +
                    "explicit Shizuku or " +
                    "accessibility permission request; no mobile automation backend is required.",
            inputSchema =
                singleField(
                    "permission",
                    buildJsonObject {
                        put("type", "string")
                        put(
                            "description",
                            "Use notifications to post Helix's own notifications or reminders. " +
                                "Use notificationListener to read notifications from other apps. " +
                                "These grants are independent. Select both only if both " +
                                "capabilities are requested.",
                        )
                        put("minLength", 1)
                        put("maxLength", 160)
                    },
                ),
            outputSchema =
                receiptSchema(
                    PermissionRequestStatus.entries
                        .filterNot { it == PermissionRequestStatus.REQUESTED }
                        .map { it.wire } +
                        listOf("granted", "not-granted"),
                    includeDispatch = true,
                ),
            discovery =
                ToolDiscoveryHints(
                    category = "device",
                    keywords = setOf("permission", "accessibility", "settings"),
                ),
        ).withModelInputShape(fieldDescriptions = true)

    fun singleField(
        name: String,
        field: JsonObject,
    ) = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject { put(name, field) })
        put("required", JsonArray(listOf(JsonPrimitive(name))))
        put("additionalProperties", false)
    }

    fun receiptSchema(
        statuses: List<String>,
        includeDispatch: Boolean = false,
    ) = buildJsonObject {
        put("type", "object")
        put(
            "properties",
            buildJsonObject {
                put(
                    "status",
                    buildJsonObject {
                        put("type", "string")
                        put("enum", JsonArray(statuses.map { JsonPrimitive(it) }))
                    },
                )
                if (includeDispatch) {
                    put(
                        "dispatch",
                        buildJsonObject {
                            put("type", "string")
                            val modes = listOf("request-launched", "settings-launched")
                            put("enum", JsonArray(modes.map { JsonPrimitive(it) }))
                        },
                    )
                }
                for (field in listOf("reason", "userAction")) put(field, buildJsonObject { put("type", "string") })
            },
        )
        put("required", JsonArray(listOf(JsonPrimitive("status"))))
        put("additionalProperties", false)
    }

    fun receipt(
        status: String,
        recovery: PermissionRecovery?,
        dispatch: String? = null,
    ) = buildJsonObject {
        if (dispatch != null) put("dispatch", dispatch)
        put("status", status)
        if (recovery != null) {
            put("reason", recovery.reason)
            put("userAction", recovery.userAction)
        }
    }

    fun executor(
        readOnly: Boolean = false,
        request: (String, ExecutableToolCall) -> ToolExecutorResult,
    ): ToolExecutor =
        object : ToolExecutor {
            override val supportsCooperativeCancellation = true
            override val deadlineEffects =
                ToolDeadlineEffects(
                    "Permission operation timed out before any prompt was launched.",
                    if (readOnly) null else "Dispatch possible. Check hilex_permission_status; do not replay.",
                )

            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                stopBeforeLaunch(call)?.let { return it }
                val name = (call.args["permission"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                return if (name.isNullOrBlank() || name.length > 160) {
                    ToolExecutorResult.Failed("Invalid permission name")
                } else {
                    request(name, call)
                }
            }
        }

    fun register(
        registry: ToolRegistry,
        context: Context,
    ) = registry.register(
        descriptor(),
        executor {
            permission,
            call,
            ->
            requestSystemPermission(context, permission, call)
        },
    )

    fun stopBeforeLaunch(call: ExecutableToolCall): ToolExecutorResult? =
        when {
            call.cancel.isCancelled() -> ToolExecutorResult.Cancelled
            !Instant.now().isBefore(call.deadline) -> ToolExecutorResult.TimedOut
            else -> null
        }

    fun result(
        status: PermissionRequestStatus,
        recovery: PermissionRecovery? = null,
    ): ToolExecutorResult {
        val output = receipt(status.wire, recovery)
        return when (status) {
            PermissionRequestStatus.GRANTED -> ToolExecutorResult.Completed(output)
            PermissionRequestStatus.REQUESTED -> error("Dispatch is not a terminal permission result")
            else -> ToolExecutorResult.FailedWithOutput(output)
        }
    }
}
