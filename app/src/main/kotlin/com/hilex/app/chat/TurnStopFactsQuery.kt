package com.hilex.app.chat

import com.hilex.app.approval.StorageAuditSink
import com.hilex.core.model.ToolCallState
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.presentation.StopActionFact
import com.hilex.feature.conversation.presentation.TurnStopFacts
import com.hilex.feature.conversation.presentation.stopEffect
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
