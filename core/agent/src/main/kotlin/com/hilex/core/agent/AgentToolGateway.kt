package com.hilex.core.agent

import com.hilex.core.model.ModelRequest
import com.hilex.core.workspace.FileScopePath

/** Request-scoped trusted identity; model arguments cannot choose a session or Turn owner. */
data class ToolBatchRequest(
    val sessionId: String,
    val turnId: String,
    val calls: List<BufferedModelToolCall>,
    val control: RunControlConfig,
    val modelCallId: String,
) {
    init {
        require(sessionId.isNotBlank() && turnId.isNotBlank() && modelCallId.isNotBlank())
        require(calls.isNotEmpty() && calls.map { it.callId }.distinct().size == calls.size)
    }
}

/** Reports only a slot already durably settled by the host; never grants permission or starts work. */
fun interface ToolBatchObserver {
    fun settled(
        callId: String,
        sideEffectUnknown: Boolean,
    )
}

/** Execution and binding port, deliberately separate from history representation and Room state. */
interface AgentToolGateway {
    fun loopProgress(turnId: String): ToolLoopProgress.Decision

    fun resetLoopProgress(turnId: String)

    fun prepareModelCalls(
        calls: List<BufferedModelToolCall>,
        directory: FileScopePath?,
        request: ModelRequest,
        sessionId: String,
    ): List<BufferedModelToolCall>

    suspend fun executeBatch(
        request: ToolBatchRequest,
        observer: ToolBatchObserver,
    ): SettledBatch
}

/** Converts domain data to bounded history drafts; it cannot execute or approve a tool. */
interface ToolMessageMaterializer {
    fun assistantToolStepJson(batch: LocalToolCallBatch): String

    fun toolResultDraft(settled: SettledCall): TurnMessageDraft

    fun progressDraft(decision: ToolLoopProgress.Decision): TurnMessageDraft?
}
