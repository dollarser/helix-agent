package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveProcessRowsTest {
    private val turn = TurnUi("active", TurnState.WAITING_MODEL, null, null, false)
    private val user = MessageUi("question", "user", "Check the file", turn.id, 1)
    private val progress = MessageUi("progress", "assistant", "Checking", turn.id, 2, MessagePresentation.PROGRESS)
    private val call =
        ToolTimelineRow(
            turnId = turn.id,
            callId = "call",
            toolName = "read",
            requestSummary = "{}",
            stateLabel = "RUNNING",
            resultSummary = null,
            card = null,
            position = ToolTimelinePosition(3, 0),
            state = ToolCallState.RUNNING,
        )

    @Test fun oneLiveRowUpdatesAcrossModelAndToolStatesUntilFinalAnswer() {
        val waiting = screen(turn, listOf(user), emptyList())
        val live = conversationHistoryRows(waiting).filterIsInstance<ConversationRow.LiveProcess>().single()
        assertEquals(listOf(user.id, live.key), conversationHistoryRows(waiting).map { it.key })
        assertEquals(TurnState.WAITING_MODEL, live.state)
        assertFalse(live.hasDetails)

        val completedCall = call.copy(state = ToolCallState.COMPLETED, stateLabel = "COMPLETED", resultSummary = "ok")
        for ((state, tool) in listOf(TurnState.RUNNING_TOOL to call, TurnState.WAITING_MODEL to completedCall)) {
            val screen = screen(turn.copy(state = state), tools = listOf(tool))
            val rows = conversationHistoryRows(screen)
            val updated = rows.filterIsInstance<ConversationRow.LiveProcess>().single()
            assertEquals(listOf(user.id, live.key), rows.map { it.key })
            assertEquals(state, updated.state)
            assertEquals(tool, updated.entry.tools.single())
            assertTrue(updated.hasDetails)
            assertFalse(updated.expanded)
            val expanded = conversationHistoryRows(screen, expandedProcesses = setOf(live.key))
            assertTrue(expanded.filterIsInstance<ConversationRow.LiveProcess>().single().expanded)
            assertEquals(listOf(user.id, live.key, progress.id, tool.timelineKey), expanded.map { it.key })
        }

        val answer = MessageUi("answer", "assistant", "Finished", turn.id, 4)
        val settled =
            screen(
                turn.copy(state = TurnState.COMPLETED),
                listOf(user, progress.copy(presentation = MessagePresentation.COMPLETED_PROGRESS), answer),
                listOf(completedCall),
            )
        val projection = conversationTimelineProjection(settled)
        assertFalse(projection.hasLiveProcess)
        assertEquals(listOf(user.id, "process-${progress.id}", answer.id), projection.rows.map { it.key })
    }

    @Test fun expandingWaitingModelRevealsEachCompletedCallInOrder() {
        val calls =
            (0..3).map { index ->
                call.copy(
                    callId = "call-$index",
                    position = ToolTimelinePosition(3, index),
                    state = ToolCallState.COMPLETED,
                    stateLabel = "COMPLETED",
                    resultSummary = "ok",
                )
            }
        val screen = screen(turn, tools = calls)
        val collapsed = conversationHistoryRows(screen)
        val live = collapsed.filterIsInstance<ConversationRow.LiveProcess>().single()
        assertEquals(listOf(user.id, live.key), collapsed.map { it.key })
        val expanded = conversationHistoryRows(screen, expandedProcesses = setOf(live.key))
        assertEquals(listOf(user.id, live.key, progress.id) + calls.map { it.timelineKey }, expanded.map { it.key })
    }

    @Test fun exceptionalTurnsLeaveActivityDetailsVisible() {
        for (state in listOf(
            TurnState.CANCELLING,
            TurnState.NEEDS_REVIEW,
            TurnState.INTERRUPTED,
            TurnState.CANCELLED,
            TurnState.FAILED,
        )) {
            val projection = conversationTimelineProjection(screen(turn.copy(state = state, errorLabel = "Failed")))
            assertFalse(state.name, projection.hasLiveProcess)
            assertEquals(
                state.name,
                listOf(
                    user.id,
                    progress.id,
                    call.timelineKey,
                ),
                projection.rows.filterIsInstance<ConversationRow.Content>().map {
                    it.key
                },
            )
            if (state ==
                TurnState.FAILED
            ) {
                assertEquals(
                    "Failed",
                    projection.rows
                        .filterIsInstance<ConversationRow.Error>()
                        .single()
                        .label,
                )
            }
        }
    }

    @Test fun approvalAndRecoveryStayAccessibleWithoutExpanding() {
        val attentionCalls =
            listOf(
                call.copy(state = ToolCallState.AWAITING_APPROVAL, stateLabel = "AWAITING_APPROVAL"),
                call.copy(state = ToolCallState.FAILED, stateLabel = "FAILED"),
                call.copy(prootRecoveryAvailable = true),
            )
        for (tool in attentionCalls) {
            val projection = conversationTimelineProjection(screen(tools = listOf(tool)))
            assertFalse(tool.toString(), projection.hasLiveProcess)
            val content =
                projection.rows.filterIsInstance<ConversationRow.Content>().single {
                    it.key ==
                        tool.timelineKey
                }
            assertEquals(tool, (content.content as ConversationContent.Tool).value)
        }
        val recovery = SubscriptionRecoveryUi(turn.id, "model-call", localResultAvailable = true)
        val projection = conversationTimelineProjection(screen().copy(subscriptionRecoveries = listOf(recovery)))
        assertFalse(projection.hasLiveProcess)
        assertEquals(
            listOf(recovery),
            projection.rows
                .filterIsInstance<ConversationRow.Operations>()
                .single()
                .entry.recoveries,
        )
    }

    @Test fun searchRevealsOriginalDetailsAndStreamingTextRemainsInTheCollapsedTimeline() {
        val active = turn.copy(state = TurnState.RECEIVING_MODEL, streamingText = "partial answer")
        val body = MessageUi("body", "assistant", "Earlier answer", turn.id, 4)
        val screen = screen(active, listOf(user, progress, body))
        val collapsed = conversationTimelineProjection(screen)
        assertTrue(collapsed.hasLiveProcess)
        assertEquals(body.id, collapsed.rows[collapsed.messageIndices.getValue(body.id)].key)
        val stream = collapsed.rows.filterIsInstance<ConversationRow.Progress>().single()
        assertEquals(active.streamingText, stream.turn.streamingText)
        assertEquals(stream.key, findMatches("partial answer", collapsed).single().targetId)

        val revealed = conversationTimelineProjection(screen, conversationHistoryRows(screen, revealProcesses = true))
        for ((query, key) in listOf(
            "Checking" to progress.id,
            "read" to call.timelineKey,
            "partial answer" to stream.key,
        )) {
            val match = findMatches(query, revealed).single()
            assertEquals(key, match.targetId)
            assertEquals(key, revealed.rows[match.listIndex].key)
        }
    }

    private fun screen(
        active: TurnUi = turn.copy(state = TurnState.RUNNING_TOOL),
        messages: List<MessageUi> = listOf(user, progress),
        tools: List<ToolTimelineRow> = listOf(call),
    ) = ChatScreenState(
        sessions = emptyList(),
        openSessionId = "session",
        selectedModel = null,
        messages = messages,
        toolTimeline = tools,
        turns = listOf(active),
        activeTurn = active,
        pendingDisclosure = null,
        blockedReason = null,
        retryTargetTurnId = null,
    )
}
