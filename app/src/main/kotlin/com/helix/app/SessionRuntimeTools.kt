package com.helix.app

import com.helix.app.chat.NativeJavascriptOwnership
import com.helix.app.chat.UserQuestionService
import com.helix.app.chat.UserQuestionTool
import com.helix.runtime.quickjs.JsCancellation
import com.helix.runtime.quickjs.JsExecuteParams
import com.helix.runtime.quickjs.JsExecutionClient
import com.helix.runtime.quickjs.JsExecutionState
import com.helix.runtime.quickjs.tool.CodeJavascriptRunTool
import com.helix.tools.framework.ExecutableToolCall
import com.helix.tools.framework.ExecutionOwnership
import com.helix.tools.framework.ToolExecutor
import com.helix.tools.framework.ToolRegistry

// Live observation only. A missing mapping or Binder state says nothing about terminal effects.
internal class SessionRuntimeTools(
    private val client: JsExecutionClient,
) {
    private val active = java.util.concurrent.ConcurrentHashMap<Pair<String?, String>, String>()

    fun evaluatingExecutionId(
        turnId: String,
        callId: String,
    ): String? = active[turnId to callId]?.takeIf { client.executionState(it) == JsExecutionState.EVALUATING }

    fun execute(
        call: ExecutableToolCall,
        params: JsExecuteParams,
        cancel: JsCancellation?,
    ): com.helix.runtime.quickjs.JsExecutionResult {
        val key = call.turnId to call.toolCallId
        active[key] = params.executionId
        return try {
            client.execute(params, cancel)
        } finally {
            active.remove(key, params.executionId)
        }
    }
}

internal fun registerSessionRuntimeTools(
    registry: ToolRegistry,
    javascript: SessionRuntimeTools,
    questions: UserQuestionService,
    ownership: ExecutionOwnership,
    bridgeProvider: com.helix.tools.framework.HostToolBridgeProvider,
    afterNative: () -> Unit = {},
) {
    val nativeOwner = NativeJavascriptOwnership(ownership)
    registry.register(
        CodeJavascriptRunTool.descriptor(),
        ownership.nativeExecutor(
            com.helix.app.runtimebridge.ScriptToolBridgeExecutor(
                object : ToolExecutor {
                    // This wrapper always invokes the cooperative QuickJS executor with the caller's signal.
                    override val supportsCooperativeCancellation = true

                    override fun execute(call: ExecutableToolCall) =
                        CodeJavascriptRunTool
                            .executor { params, cancel ->
                                val invokeRuntime = { javascript.execute(call, params, cancel) }
                                if (params.nativeAccess) {
                                    try {
                                        nativeOwner.execute(call.toolCallId, params.executionId, invokeRuntime)
                                    } finally {
                                        afterNative()
                                    }
                                } else {
                                    javascript.execute(call, params, cancel)
                                }
                            }.execute(call)
                },
                bridgeProvider,
            ),
        ),
    )
    UserQuestionTool.register(registry, questions, ownership::metadataExecutor)
}
