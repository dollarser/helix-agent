package com.hilex.feature.conversation.application

import com.hilex.core.agent.RecoveryInspectionSnapshot
import com.hilex.core.agent.TurnSubmissionCommands
import com.hilex.core.agent.TurnSubmissionResult

interface ConversationTurnCommands : TurnSubmissionCommands {
    suspend fun inspectRecovery(
        parentId: String,
        snapshot: RecoveryInspectionSnapshot,
    ): TurnSubmissionResult

    fun revokeGoalIntent(sessionId: String)
}
