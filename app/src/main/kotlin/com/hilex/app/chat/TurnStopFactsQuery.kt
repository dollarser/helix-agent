package com.hilex.app.chat

import com.hilex.core.model.ToolCallState
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.presentation.StopActionFact
import com.hilex.feature.conversation.presentation.TurnStopFacts
import com.hilex.feature.conversation.presentation.stopEffect

internal fun loadStopFacts(
    storage: HelixStorage,
    turnId: String,
): TurnStopFacts =
    TurnStopFacts(
        storage.toolCalls.listByTurn(turnId).map { call ->
            val result = storage.toolResults.byToolCall(call.id)
            StopActionFact(
                call.callId,
                call.name,
                stopEffect(
                    ToolCallState.entries.firstOrNull { it.name == call.state },
                    result?.status,
                    result?.verified == true,
                    call.executionStarted == false,
                ),
            )
        },
        storage.artifacts.listByTurn(turnId).count { it.purpose == "OUTPUT" },
    )
