package com.hilex.app.application.agent

import com.hilex.core.agent.GoalBudgetDefaults
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.SubmitTurnCommand

internal fun SubmitTurnCommand.runControl(): RunControlConfig =
    RunControlConfig(
        mode = mode,
        chatToolsEnabled = chatToolsEnabled,
        budgets = budgets,
        reasoning = reasoning,
        goalBudgets = goalBudgets ?: GoalBudgetDefaults.VALUE,
    )

/** Approved human-request facts retained only for their original Turn; not a new approval source. */
internal data class GoalUserRequest(
    val sessionId: String,
    val providerId: String,
    val control: RunControlConfig,
    val providerSnapshot: String,
    val sourceMessageId: String? = null,
    val inputId: String? = null,
)
