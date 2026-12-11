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

    class Notice(
        val turnId: String,
        val notice: com.hilex.core.agent.TurnInterruptionNotice,
    ) : ConversationRow("turn-notice-$turnId")

    class Recovery(
        val panel: TurnRecoveryPanelUi,
        val error: Error?,
    ) : ConversationRow("recovery-${panel.turnId}")

    class Progress(
        val turn: TurnUi,
        val showState: Boolean = true,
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
            screen.replylessNotices[entry.key]?.let { add(ConversationRow.Notice(entry.key, it)) }
            if (entry.key != screen.activeTurn?.id) {
                addErrorAndRecovery(
                    turn,
                    false,
                    screen.recoveryPanels[entry.key],
                    entry.key in screen.replylessNotices || entry.messages.any { it.interruptionNotice != null },
                )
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
                val noticeShown =
                    active.id in screen.replylessNotices ||
                        screen.messages.any { it.turnId == active.id && it.interruptionNotice != null }
                if (!active.state.isTerminal || active.state == TurnState.CANCELLED) {
                    add(
                        ConversationRow.Progress(
                            active,
                            showState =
                                active.state != TurnState.NEEDS_REVIEW || !noticeShown,
                        ),
                    )
                }
                addErrorAndRecovery(
                    active,
                    true,
                    screen.recoveryPanels[active.id],
                    noticeShown,
                )
            }
        }
    return ConversationTimelineProjection(rows)
}

private fun ChatScreenState.showEmptyHint(): Boolean {
    val hasHistory = messages.isNotEmpty() || toolTimeline.isNotEmpty() || subscriptionRecoveries.isNotEmpty()
    return activeTurn == null && !hasHistory && compactions.isEmpty() && replylessNotices.isEmpty() &&
        taskLedger.isEmpty() &&
        turns.none { it.id in recoveryPanels }
}

private fun MutableList<ConversationRow>.addErrorAndRecovery(
    turn: TurnUi?,
    active: Boolean,
    panel: TurnRecoveryPanelUi?,
    noticeShown: Boolean,
) {
    val error =
        if (turn?.state == TurnState.FAILED && turn.errorLabel != null) {
            ConversationRow.Error(turn, turn.errorLabel, active)
        } else {
            null
        }
    error?.let(::add)
    if (panel != null) {
        add(ConversationRow.Recovery(panel.copy(inlineNoticeShown = noticeShown), error))
    }
}
