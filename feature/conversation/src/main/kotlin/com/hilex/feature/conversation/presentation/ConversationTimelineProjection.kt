package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState

sealed class ConversationRow(
    val key: String,
) {
    data object Older : ConversationRow("older-messages")

    data object Latest : ConversationRow("latest-messages")

    data object Empty : ConversationRow("empty-conversation")

    class Content(
        val entry: ConversationEntry,
        val content: ConversationContent,
        val firstTool: Boolean,
    ) : ConversationRow(content.key)

    class Process(
        val firstKey: String,
        val turnId: String,
        val messages: Int,
        val calls: Int,
        val firstTool: Boolean,
        val expanded: Boolean,
    ) : ConversationRow("process-$firstKey")

    class LiveProcess(
        val entry: ConversationEntry,
        val state: TurnState,
        val hasDetails: Boolean,
        val expanded: Boolean,
    ) : ConversationRow("live-process-${entry.key}")

    class Operations(
        val entry: ConversationEntry,
    ) : ConversationRow("operations-${entry.key}")

    class Error(
        val turn: TurnUi,
        val label: String,
        val active: Boolean,
    ) : ConversationRow(if (active) "turn-error" else "error-${turn.id}")

    class Recovery(
        val panel: TurnRecoveryPanelUi,
    ) : ConversationRow("recovery-${panel.turnId}")

    class Progress(
        val turn: TurnUi,
    ) : ConversationRow("streaming-${turn.id}-${turn.modelStep}")
}

class ConversationTimelineProjection internal constructor(
    val rows: List<ConversationRow>,
) {
    val hasLiveProcess = rows.any { it is ConversationRow.LiveProcess }
    val emptyConversation = ConversationRow.Empty in rows

    fun pendingApprovalIndex(turnId: String?): Int? {
        if (turnId == null) return null
        return rows
            .indexOfFirst { row ->
                val tool = ((row as? ConversationRow.Content)?.content as? ConversationContent.Tool)?.value
                tool != null && tool.turnId == turnId && tool.state == ToolCallState.AWAITING_APPROVAL
            }.takeIf { it >= 0 }
    }

    val messageIndices: Map<String, Int> =
        buildMap {
            rows.forEachIndexed { index, row ->
                val message = (row as? ConversationRow.Content)?.content as? ConversationContent.Message
                if (message != null) put(message.value.id, index)
            }
        }
}

internal fun conversationHistoryRows(
    screen: ChatScreenState,
    expandedProcesses: Set<String> = emptySet(),
    revealProcesses: Boolean = false,
): List<ConversationRow> {
    val turnsById = screen.turns.associateBy { it.id }
    return buildList {
        for (entry in conversationEntries(screen, turnsById)) {
            val turn = turnsById[entry.key] ?: screen.activeTurn?.takeIf { it.id == entry.key }
            val active = screen.activeTurn?.takeIf { it.id == entry.key }
            val live =
                active
                    ?.takeUnless { revealProcesses || entry.key in screen.recoveryPanels }
                    ?.let { liveProcessRows(entry, it.state, expandedProcesses) }
            addAll(
                live
                    ?: processHistoryRows(
                        entry,
                        turn?.state == TurnState.COMPLETED && !revealProcesses,
                        expandedProcesses,
                    ),
            )
            if (entry.recoveries.isNotEmpty()) add(ConversationRow.Operations(entry.copy(tools = emptyList())))
            if (entry.key != screen.activeTurn?.id) {
                turnsById[entry.key]?.let { addError(it, active = false) }
                screen.recoveryPanels[entry.key]?.let { addRecovery(it, entry.messages) }
            }
        }
    }
}

fun conversationTimelineProjection(
    screen: ChatScreenState,
    historyRows: List<ConversationRow> = conversationHistoryRows(screen),
): ConversationTimelineProjection {
    val active = screen.activeTurn
    val rows =
        buildList {
            if (screen.hasOlderMessages) add(ConversationRow.Older)
            if (screen.hasNewerMessages) add(ConversationRow.Latest)
            if (screen.showEmptyHint()) {
                add(ConversationRow.Empty)
            }
            addAll(historyRows)
            if (active != null) {
                if (!active.state.isTerminal || active.state == TurnState.CANCELLED) {
                    add(ConversationRow.Progress(active))
                }
                addError(active, active = true)
                screen.recoveryPanels[active.id]?.let { addRecovery(it, screen.messages) }
            }
        }
    return ConversationTimelineProjection(rows)
}

private fun ChatScreenState.showEmptyHint(): Boolean {
    val hasHistory = messages.isNotEmpty() || toolTimeline.isNotEmpty() || subscriptionRecoveries.isNotEmpty()
    return activeTurn == null && !hasHistory && taskLedger.isEmpty()
}

private fun MutableList<ConversationRow>.addError(
    turn: TurnUi,
    active: Boolean,
) {
    if (turn.state == TurnState.FAILED && turn.errorLabel != null) {
        add(ConversationRow.Error(turn, turn.errorLabel, active))
    }
}

private fun MutableList<ConversationRow>.addRecovery(
    panel: TurnRecoveryPanelUi,
    messages: List<MessageUi>,
) {
    val inline = messages.any { it.turnId == panel.turnId && it.interruptionNotice != null }
    add(ConversationRow.Recovery(panel.copy(inlineNoticeShown = inline)))
}
