package com.hilex.feature.conversation.presentation

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.R

/** Read-only presentation of the active turn; it never starts or retries work. */
@Composable
@Suppress("FunctionName")
fun TurnProgressLabel(
    state: TurnState,
    turnId: String,
    timeline: List<ToolTimelineRow>,
) {
    val tools =
        remember(turnId, timeline) { CommandTitle.attachOriginalTitles(timeline).filter { it.turnId == turnId } }
    val label = turnProgressText(state, awaitingApproval = false, tools = tools)
    if (label != null) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("chat-turn-progress").semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
internal fun turnProgressText(
    state: TurnState,
    awaitingApproval: Boolean,
    tools: List<ToolTimelineRow>,
): String? {
    val label =
        when (state) {
            TurnState.CREATED, TurnState.BUILDING_CONTEXT -> {
                R.string.chat_preparing
            }

            TurnState.WAITING_MODEL -> {
                R.string.chat_waiting_model
            }

            TurnState.RECEIVING_MODEL -> {
                R.string.chat_receiving_model
            }

            TurnState.RUNNING_TOOL -> {
                return runningToolLabel(awaitingApproval, tools)
            }

            TurnState.RECORDING_TOOL_RESULT -> {
                R.string.chat_recording_result
            }

            TurnState.CANCELLING -> {
                R.string.chat_cancelling
            }

            TurnState.NEEDS_REVIEW -> {
                R.string.tasks_state_needs_review
            }

            TurnState.INTERRUPTED -> {
                R.string.chat_interrupted
            }

            TurnState.CANCELLED -> {
                R.string.chat_cancelled
            }

            TurnState.COMPLETED, TurnState.FAILED -> {
                null
            }
        }
    return label?.let { stringResource(it) }
}

@Composable
private fun runningToolLabel(
    awaitingApproval: Boolean,
    tools: List<ToolTimelineRow>,
): String {
    if (awaitingApproval ||
        tools.any { it.state == ToolCallState.AWAITING_APPROVAL || it.card?.state == ApprovalCardState.PENDING }
    ) {
        return stringResource(R.string.chat_waiting_approval)
    }
    val running = tools.filter { it.state == ToolCallState.RUNNING }
    return when (running.size) {
        0 -> {
            val label =
                when {
                    tools.any { it.state == ToolCallState.NEEDS_REVIEW } -> R.string.tasks_state_needs_review
                    tools.any { it.state == ToolCallState.INTERRUPTED } -> R.string.chat_interrupted
                    tools.isNotEmpty() && tools.all { it.state.isTerminal } -> R.string.chat_recording_result
                    else -> R.string.chat_preparing
                }
            stringResource(label)
        }

        1 -> {
            val row = running.single()
            ToolPurpose.text(row.toolName, row.requestSummary, row.modelIntent, row.originalJob)
        }

        else -> {
            stringResource(R.string.chat_running_tool_count, running.size)
        }
    }
}
