package com.hilex.app.test

import com.helix.core.model.ToolCallState
import com.helix.core.storage.HelixStorage

internal fun HelixStorage.pendingApprovalIdsOn(sessionId: String): List<String> =
    turns.listBySession(sessionId).flatMap { turn ->
        toolCalls
            .listByTurn(turn.id)
            .filter { it.state == ToolCallState.AWAITING_APPROVAL.name }
            .mapNotNull { approvals.byToolCall(it.callId)?.id }
    }

/** Waits for the durable record. Tests that need the card to be visible wait for it separately. */
internal fun HelixStorage.approvalIdOf(
    toolCallId: String,
    timeoutMs: Long = 15_000,
): String {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        approvals.byToolCall(toolCallId)?.let { return it.id }
        Thread.sleep(50)
    }
    error("no pending approval record for $toolCallId")
}
