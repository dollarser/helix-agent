package com.hilex.tools.android

import android.os.Build
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.ToolName
import com.hilex.core.model.ToolOperationClass
import com.hilex.core.model.ToolVersion
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.Idempotency
import com.hilex.tools.framework.ToolDescriptor
import com.hilex.tools.framework.ToolDiscoveryHints
import com.hilex.tools.framework.ToolExecutor
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolOrigin
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

internal object DeviceInfoTool : ToolExecutor {
    fun descriptor(): ToolDescriptor {
        val text = buildJsonObject { put("type", "string") }
        val fields =
            buildJsonObject {
                put("manufacturer", text)
                put("model", text)
                put("androidVersion", text)
                put("apiLevel", integerSchema("Android SDK API level"))
                put("hardware", text)
            }
        return ToolDescriptor(
            name = ToolName("device_info"),
            version = ToolVersion(1),
            description = "Read this phone's manufacturer, model, Android OS version, API level and hardware platform.",
            inputSchema = objectSchema(buildJsonObject {}, emptyList()),
            outputSchema = objectSchema(fields, fields.keys.toList()),
            operationClass = ToolOperationClass.READ_ONLY,
            timeout = 5.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery =
                ToolDiscoveryHints(
                    category = "device",
                    keywords = setOf("设备信息", "手机型号", "安卓版本", "硬件平台"),
                ),
        ).withModelInputShape()
    }

    override fun execute(call: ExecutableToolCall): ToolExecutorResult {
        if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
        return ToolExecutorResult.Completed(
            buildJsonObject {
                put("manufacturer", Build.MANUFACTURER)
                put("model", Build.MODEL)
                put("androidVersion", Build.VERSION.RELEASE)
                put("apiLevel", Build.VERSION.SDK_INT)
                put("hardware", Build.HARDWARE)
            },
        )
    }
}
