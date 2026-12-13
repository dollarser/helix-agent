package com.hilex.core.agent

import com.hilex.core.model.ToolDispatchOutcome

/**
 * A settled tool call: the model call id, its tool name, the durable outcome. Lives in the
 * agent package (not the host execution adapter) because it is the loop's port
 * currency (HX2-02): [AgentToolGateway.executeBatch] returns them and
 * [ToolMessageMaterializer.toolResultDraft] turns each into a persisted message draft.
 */
data class SettledCall(
    val callId: String,
    val toolName: String,
    val outcome: ToolDispatchOutcome,
    val resultReference: String? = null,
    /** From the original trusted binding and arguments; result JSON cannot claim this identity. */
    val nativeScreenImageRequest: Boolean = false,
)

/** One fully persisted tool batch. UNKNOWN calls are explicit loop control, not exceptions. */
data class SettledBatch(
    val calls: List<SettledCall>,
    val reviewCallIds: List<String>,
    val inspectInCurrentTurn: Boolean = false,
) {
    init {
        require(!inspectInCurrentTurn || reviewCallIds.isNotEmpty())
        require(reviewCallIds.distinct().size == reviewCallIds.size) { "duplicate review call id" }
        val settledIds = calls.mapTo(hashSetOf()) { it.callId }
        require(reviewCallIds.all { it in settledIds }) { "review call must belong to settled batch" }
    }

    val requiresReview: Boolean
        get() = reviewCallIds.isNotEmpty()
}
