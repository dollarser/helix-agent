package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState

/** A stable activity line across model/tool transitions. Attention states keep the normal timeline. */
internal fun liveProcessRows(
    entry: ConversationEntry,
    state: TurnState,
    expandedProcesses: Set<String>,
): List<ConversationRow>? {
    val routine = !state.isTerminal && state !in setOf(TurnState.CANCELLING, TurnState.NEEDS_REVIEW)
    val needsAttention = entry.recoveries.isNotEmpty() || entry.tools.any { !it.isRoutineActivity() }
    if (!routine || needsAttention) return null
    val contents = entry.timeline
    val firstDetail = contents.indexOfFirst { it.isActivityDetail() }
    val live =
        ConversationRow.LiveProcess(
            entry,
            state,
            firstDetail >= 0,
            "live-process-${entry.key}" in expandedProcesses,
        )
    return buildList {
        contents.forEachIndexed { index, content ->
            if (index == firstDetail) add(live)
            if (!content.isActivityDetail() || live.expanded) add(ConversationRow.Content(entry, content, false))
        }
        if (firstDetail < 0) add(live)
    }
}

private fun ConversationContent.isActivityDetail(): Boolean =
    when (this) {
        is ConversationContent.Compacted -> false
        is ConversationContent.Message -> value.isFoldableProgress()
        else -> true
    }

private fun ToolTimelineRow.isRoutineActivity(): Boolean =
    canFoldInHistory() || (
        state in setOf(ToolCallState.PENDING, ToolCallState.RUNNING) &&
            position != null && card == null && !prootRecoveryAvailable && !prootRecoveryBusy &&
            prootRecoveryReport == null && !prootResultUnavailable && prootRecoveredOutput == null
    )
