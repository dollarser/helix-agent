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

object AndroidShareTool {
    const val NAME: String = "device_share_text"

    const val VERSION: Int = 1

    fun descriptor(): ToolDescriptor =
        ToolDescriptor(
            name = ToolName(NAME),
            version = ToolVersion(VERSION),
            description =
                "Share [text] (optional [title]) through the device's system share chooser. The text " +
                    "is previewed in the approval card before the user approves. Helix never picks a " +
                    "target app itself — the user always chooses. A launched chooser is not proof of delivery " +
                    "or saving. To save directly to a connected cloud service, use that connector’s save tool.",
            inputSchema =
                objectSchema(
                    properties =
                        buildJsonObject {
                            put("text", stringSchema(MAX_SHARE_TEXT, "The text to share."))
                            put("title", stringSchema(MAX_SHARE_SUBJECT, "Optional share subject."))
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
                                    listOf(ST_CHOOSER_OPENED, ST_NO_HANDLER),
                                    "chooser-opened, or no-handler (no app to share to).",
                                ),
                            )
                            put("reason", stringSchema(128, "Stable note or error; empty on a launched share."))
                        },
                    required = listOf("status", "reason"),
                ),
            operationClass = ToolOperationClass.EXTERNAL_ACTION,
            timeout = 30.seconds,
            maxOutputBytes = 4096,
            requiredCapabilities = emptySet(),
            idempotency = Idempotency.NON_IDEMPOTENT,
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
                    strArg(call.args, "text", MAX_SHARE_TEXT)
                        ?: return ToolExecutorResult.Failed(
                            "invalid 'device_share_text' arguments: 'text' must be a non-empty string",
                        )
                val subject = (call.args["title"] as? JsonPrimitive)?.content.orEmpty()
                val out = bridge.share(text, subject)
                val status =
                    when (out.status) {
                        ShareStatus.CHOOSER_OPENED -> ST_CHOOSER_OPENED
                        ShareStatus.NO_HANDLER -> ST_NO_HANDLER
                        ShareStatus.ERROR -> return ToolExecutorResult.Failed(bounded(out.reason))
                    }
                return ToolExecutorResult.Completed(
                    buildJsonObject {
                        put("status", JsonPrimitive(status))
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
