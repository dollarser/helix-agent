@file:Suppress("TooManyFunctions") // android.*/clipboard.* tools share the internal schema/arg helpers

package com.hilex.tools.android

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
import com.hilex.tools.framework.ToolRegistry
import com.hilex.tools.framework.withModelInputShape
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.time.Duration.Companion.seconds

object ClipboardWriteTool {
    const val NAME: String = "device_clipboard_write"

    const val VERSION: Int = 1

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Write [text] to the device's system clipboard. Refused unless Helix is the " +
                    "visible-foreground app.",
            inputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put("text", stringSchema(MAX_CLIPBOARD_WRITE, "The text to place on the clipboard."))
                        },
                    required = listOf("text"),
                ),
            outputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put(
                                "status",
                                enumSchema(
                                    listOf(ST_WRITTEN, ANDROID_SYSTEM_REFUSED),
                                    "written, or refused (not the visible-foreground app).",
                                ),
                            )
                            put("length", integerSchema("The char count written (0 when refused)."))
                            put(
                                "reason",
                                stringSchema(128, "not-foreground on a refusal or an error note; empty on a write."),
                            )
                        },
                    required = listOf("status", "length", "reason"),
                ),
            operationClass = ToolOperationClass.EXTERNAL_ACTION,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.IDEMPOTENT,
            executionTarget = ExecutionTargetType.LOCAL_ANDROID,
            origin = ToolOrigin.BuiltInOrigin,
            discovery = ToolDiscoveryHints(category = "device"),
        ).withModelInputShape(fieldDescriptions = true)

    fun executor(bridge: AndroidSystemBridge): ToolExecutor =
        object : ToolExecutor {
            @Suppress("ReturnCount")
            override fun execute(call: ExecutableToolCall): ToolExecutorResult {
                if (call.cancel.isCancelled()) return ToolExecutorResult.Cancelled
                val text =
                    strArg(call.args, "text", MAX_CLIPBOARD_WRITE)
                        ?: return ToolExecutorResult.Failed(
                            "invalid 'device_clipboard_write' arguments: 'text' must be a non-empty string",
                        )
                val out = bridge.clipboardWrite(text)
                val status =
                    when (out.status) {
                        ClipboardWriteStatus.WRITTEN -> ST_WRITTEN
                        ClipboardWriteStatus.REFUSED -> ANDROID_SYSTEM_REFUSED
                        ClipboardWriteStatus.ERROR -> return ToolExecutorResult.Failed(bounded(out.reason))
                    }
                return ToolExecutorResult.Completed(
                    buildJsonObject {
                        put("status", JsonPrimitive(status))
                        put("length", JsonPrimitive(out.length))
                        put("reason", JsonPrimitive(out.reason))
                    },
                )
            }
        }

    fun register(
        registry: ToolRegistry,
        bridge: AndroidSystemBridge,
    ) {
        val d = descriptor()

        registry.register(d, executor(bridge))
    }
}
