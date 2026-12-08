package com.hilex.feature.conversation.application

import com.hilex.core.agent.RecoveryInspectionSnapshot
import com.hilex.core.agent.TurnSubmissionCommands
import com.hilex.feature.conversation.application.recovery.RecoveryDisposition

interface ConversationTurnCommands : TurnSubmissionCommands {
    suspend fun inspectRecovery(
        parentId: String,
        snapshot: RecoveryInspectionSnapshot?,
    ): RecoveryDisposition

    fun revokeGoalIntent(sessionId: String)
}
