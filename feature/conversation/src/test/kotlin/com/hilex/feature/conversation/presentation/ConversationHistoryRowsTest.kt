package com.hilex.feature.conversation.presentation

import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import org.junit.Assert.assertEquals
import org.junit.Test

class ConversationHistoryRowsTest {
    private val turn = TurnUi("turn", TurnState.COMPLETED, null, null, false)
    private val user = MessageUi("question", "user", "Please check", turn.id, 1)
    private val progress =
        MessageUi("progress", "assistant", "Checking", turn.id, 2, MessagePresentation.COMPLETED_PROGRESS)
    private val answer = MessageUi("answer", "assistant", "Done", turn.id, 9)
    private val first = tool("first", 0)
    private val second = tool("second", 1)

    @Test fun completedProgressAndConsecutiveCallsExpandInOriginalOrder() {
        val screen = screen(tools = listOf(second, first))
        val rows = conversationHistoryRows(screen)
        val row = rows.filterIsInstance<ConversationRow.Process>().single()
        assertEquals(listOf(user.id, "process-${progress.id}", answer.id), rows.map { it.key })

        val expanded = conversationHistoryRows(screen, expandedProcesses = setOf(row.key))
        assertEquals(
            listOf(user.id, progress.id, first.timelineKey, second.timelineKey, answer.id),
            contentKeys(expanded),
        )
    }

    @Test fun compactionSeparatesProcessGroupsWithoutBeingFoldedIntoEither() {
        val checkpoint = ConversationContent.Compacted("checkpoint", turn.id, 4)
        val later = progress.copy(id = "later", sequence = 5)
        val history = screen(messages = listOf(user, progress, later, answer), tools = listOf(first))
        val screen = history.copy(compactions = listOf(checkpoint))
        val rows = conversationHistoryRows(screen)
        assertEquals(
            listOf(user.id, "process-progress", checkpoint.key, "process-later", answer.id),
            rows.map { it.key },
        )
        val expanded = conversationHistoryRows(screen, setOf("process-progress", "process-later"))
        assertEquals(
            listOf(user.id, progress.id, first.timelineKey, checkpoint.key, later.id, answer.id),
            contentKeys(expanded),
        )
    }

    @Test fun revealingProcessesMakesOriginalMessageAndIndividualCallsSearchable() {
        val screen = screen(tools = listOf(first, second))
        val projection = conversationTimelineProjection(screen, conversationHistoryRows(screen, revealProcesses = true))
        val match = findMatches("Checking", projection).single()
        assertEquals(progress.id, match.targetId)
        assertEquals(progress.id, projection.rows[match.listIndex].key)
        val tools = findMatches("read", projection)
        assertEquals(listOf(first.timelineKey, second.timelineKey), tools.map { it.targetId })
        tools.forEach { assertEquals(true, it.targetId in contentKeys(listOf(projection.rows[it.listIndex]))) }
    }

    @Test fun ordinaryBodyAndTurnBoundariesKeepExpansionLocal() {
        val body = answer.copy(id = "body", sequence = 4)
        val later = progress.copy(id = "later", sequence = 5)
        val other = turn.copy(id = "other")
        val otherProgress = progress.copy(id = "other-progress", turnId = other.id)
        val otherAnswer = answer.copy(id = "other-answer", turnId = other.id)
        val screen =
            screen(
                messages = listOf(user, progress, body, later, answer, otherProgress, otherAnswer),
                turns = listOf(turn, other),
            )
        val rows = conversationHistoryRows(screen)
        assertEquals(
            listOf(
                user.id,
                "process-${progress.id}",
                body.id,
                "process-${later.id}",
                answer.id,
                "process-${otherProgress.id}",
                otherAnswer.id,
            ),
            rows.map { it.key },
        )
        val row = rows.filterIsInstance<ConversationRow.Process>().first()
        val expanded = conversationHistoryRows(screen, expandedProcesses = setOf(row.key))
        assertEquals(listOf(user.id, progress.id, body.id, answer.id, otherAnswer.id), contentKeys(expanded))
    }

    @Test fun incompleteTurnOrMissingFinalAnswerKeepsProcessContentsVisible() {
        for (state in TurnState.entries.filter { it != TurnState.COMPLETED }) {
            val screen = screen(turns = listOf(turn.copy(state = state)), tools = listOf(first))
            assertEquals(
                state.name,
                listOf(user.id, progress.id, first.timelineKey, answer.id),
                contentKeys(conversationHistoryRows(screen)),
            )
        }
        val other = turn.copy(id = "other")
        val screen =
            screen(
                messages = listOf(user, progress, answer.copy(turnId = other.id)),
                turns = listOf(turn, other),
                tools = listOf(first),
            )
        assertEquals(
            listOf(user.id, progress.id, first.timelineKey, answer.id),
            conversationHistoryRows(screen).map { it.key },
        )
    }

    @Test fun processBeginningWithAToolUsesItsOriginalContentKey() {
        val later = progress.copy(sequence = 4)
        val screen = screen(messages = listOf(user, later, answer), tools = listOf(first))
        val row = conversationHistoryRows(screen).filterIsInstance<ConversationRow.Process>().single()
        assertEquals("process-${first.timelineKey}", row.key)
        val expanded = conversationHistoryRows(screen, expandedProcesses = setOf(row.key))
        assertEquals(listOf(user.id, first.timelineKey, later.id, answer.id), contentKeys(expanded))
    }

    @Test fun blankFinalBodyCannotAuthorizeFolding() {
        val screen = screen(messages = listOf(user, progress, answer.copy(content = " ")), tools = listOf(first))
        assertEquals(
            listOf(user.id, progress.id, first.timelineKey, answer.id),
            conversationHistoryRows(screen).map { it.key },
        )
    }

    @Test fun onlyPositionedConfirmedProgressIsFolded() {
        val visibleMessages =
            listOf(
                progress.copy(presentation = MessagePresentation.PROGRESS),
                progress.copy(sequence = null),
            )
        for (message in visibleMessages) {
            val screen = screen(messages = listOf(user, message, answer))
            assertEquals(
                message.toString(),
                listOf(user.id, message.id, answer.id),
                conversationHistoryRows(screen).map { it.key },
            )
        }
    }

    @Test fun exceptionalUnpositionedAndRecoverableCallsRemainVisible() {
        val unsafe =
            ToolCallState.entries.filter { it != ToolCallState.COMPLETED }.map {
                first.copy(
                    state = it,
                    stateLabel = it.name,
                )
            } +
                listOf(
                    first.copy(position = null),
                    first.copy(
                        toolName = "mobile_click",
                        resultSummary = """{"status":"DISPATCHED","observationStatus":"UNSETTLED"}""",
                    ),
                    first.copy(prootRecoveryAvailable = true),
                )
        for (call in unsafe) {
            val screen = screen(tools = listOf(call, second))
            val rows = conversationHistoryRows(screen)
            val visible = rows.filterIsInstance<ConversationRow.Content>().map { it.content }
            assertEquals(
                call.toString(),
                listOf(call),
                visible.filterIsInstance<ConversationContent.Tool>().map { it.value }.filter {
                    it.callId ==
                        call.callId
                },
            )
        }
    }

    @Test fun subscriptionRecoveryKeepsItsOriginalActionOnTheTimeline() {
        val recovery = SubscriptionRecoveryUi(turn.id, "model-call", localResultAvailable = true)
        val screen = screen(tools = listOf(first)).copy(subscriptionRecoveries = listOf(recovery))
        val operations = conversationHistoryRows(screen).filterIsInstance<ConversationRow.Operations>().single()
        assertEquals(listOf(recovery), operations.entry.recoveries)
    }

    private fun contentKeys(rows: List<ConversationRow>): List<String> =
        rows.filterIsInstance<ConversationRow.Content>().flatMap { row ->
            when (val content = row.content) {
                is ConversationContent.Compacted -> listOf(content.key)
                is ConversationContent.Message -> listOf(content.value.id)
                is ConversationContent.Tool -> listOf(content.value.timelineKey)
                is ConversationContent.ToolGroup -> content.values.map { it.timelineKey }
            }
        }

    private fun tool(
        id: String,
        index: Int,
    ) = ToolTimelineRow(
        turnId = turn.id,
        callId = id,
        toolName = "read",
        requestSummary = "{}",
        stateLabel = "COMPLETED",
        resultSummary = "ok",
        card = null,
        position = ToolTimelinePosition(3, index),
        state = ToolCallState.COMPLETED,
    )

    private fun screen(
        messages: List<MessageUi> = listOf(user, progress, answer),
        tools: List<ToolTimelineRow> = emptyList(),
        turns: List<TurnUi> = listOf(turn),
    ) = ChatScreenState(
        sessions = emptyList(),
        openSessionId = "session",
        selectedModel = null,
        messages = messages,
        toolTimeline = tools,
        turns = turns,
        activeTurn = null,
        pendingDisclosure = null,
        blockedReason = null,
        retryTargetTurnId = null,
    )
}
