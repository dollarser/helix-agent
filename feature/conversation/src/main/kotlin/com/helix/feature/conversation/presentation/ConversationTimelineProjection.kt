package com.helix.feature.conversation.presentation

import com.helix.core.model.TurnState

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
    ) : ConversationRow("streaming")
}

class ConversationTimelineProjection internal constructor(
    val rows: List<ConversationRow>,
) {
    val emptyConversation = ConversationRow.Empty in rows
    val messageIndices: Map<String, Int> =
        buildMap {
            rows.forEachIndexed { index, row ->
                val message = (row as? ConversationRow.Content)?.content as? ConversationContent.Message
                if (message != null) put(message.value.id, index)
            }
        }
}

internal fun conversationHistoryRows(screen: ChatScreenState): List<ConversationRow> {
    val turnsById = screen.turns.associateBy { it.id }
    return buildList {
        for (entry in conversationEntries(screen, turnsById)) {
            var seenTool = false
            for (content in groupCompletedTools(entry.timeline)) {
                val tool = content !is ConversationContent.Message
                add(ConversationRow.Content(entry, content, tool && !seenTool))
                if (tool) seenTool = true
            }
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
