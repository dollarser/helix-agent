package com.helix.app.chat

import com.helix.app.approval.StorageAuditSink
import com.helix.core.model.ToolCallState
import com.helix.core.storage.HelixStorage
import com.helix.feature.conversation.presentation.StopActionFact
import com.helix.feature.conversation.presentation.TurnStopFacts
import com.helix.feature.conversation.presentation.stopEffect
import kotlinx.serialization.json.JsonNull

internal fun loadStopFacts(
    storage: HelixStorage,
    turnId: String,
): TurnStopFacts =
    TurnStopFacts(
        storage.toolCalls.listByTurn(turnId).map { call ->
            val result = storage.toolResults.byToolCall(call.callId)
            val dispatch = storage.auditEvents.recentByCorrelation(call.callId, "tool_dispatch", 1).singleOrNull()
            val neverStarted =
                dispatch?.actor == StorageAuditSink.ACTOR && auditProvesNotStarted(dispatch.redactedPayload)
            StopActionFact(
                call.callId,
                call.name,
                stopEffect(
                    ToolCallState.entries.firstOrNull { it.name == call.state },
                    result?.status,
                    result?.verified == true,
                    neverStarted,
                ),
            )
        },
        storage.artifacts.listByTurn(turnId).count { it.purpose == "OUTPUT" },
    )

internal fun auditProvesNotStarted(payload: String?): Boolean =
    payload?.let { StorageAuditSink.parsePayloadObject(it) }?.get("executionStartedAt") == JsonNull
