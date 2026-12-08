package com.hilex.app.ui

import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ConversationSearchController
import com.hilex.feature.conversation.presentation.MessageUi
import com.hilex.feature.conversation.presentation.RecoveryFacts
import com.hilex.feature.conversation.presentation.SubscriptionRecoveryUi
import com.hilex.feature.conversation.presentation.ToolTimelinePosition
import com.hilex.feature.conversation.presentation.ToolTimelineRow
import com.hilex.feature.conversation.presentation.TurnRecoveryPanelUi
import com.hilex.feature.conversation.presentation.TurnUi
import com.hilex.feature.conversation.presentation.conversationTimelineProjection
import com.hilex.feature.conversation.presentation.findMatches
import com.hilex.feature.conversation.presentation.recoverySummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConversationSearchTest {
    @Test fun historyNavigationRowsAreIncludedInSearchPositions() {
        val screen =
            createScreen(messages = listOf(MessageUi("hit", "user", "needle", "turn-1", 42)))
                .copy(hasOlderMessages = true, hasNewerMessages = true)
        assertEquals(2, findMatches("needle", conversationTimelineProjection(screen)).single().listIndex)
        val controller = ConversationSearchController()
        controller.onQueryChange("needle", conversationTimelineProjection(screen))
        assertEquals("hit", controller.selectTarget("hit")?.targetId)
        assertNull(controller.selectTarget("gone"))
        assertEquals("hit", controller.currentMatch?.targetId)
    }

    @Test fun searchFollowsInterleavedConversationOrder() {
        val screen =
            createScreen(
                messages =
                    listOf(
                        MessageUi("q1", "user", "match", "turn-1"),
                        MessageUi("a1", "assistant", "match", "turn-1"),
                        MessageUi("q2", "user", "match", "turn-1"),
                        MessageUi("a2", "assistant", "match", "turn-1"),
                    ),
            )
        val matches = findMatches("match", conversationTimelineProjection(screen))
        assertEquals(listOf("q1", "a1", "q2", "a2"), matches.map { it.targetId })
        assertEquals(listOf(0, 1, 2, 3), matches.map { it.listIndex })
    }

    @Test fun everyMatchingToolUsesItsOwnInlineItemIndex() {
        val screen =
            createScreen(
                messages =
                    listOf(
                        MessageUi("before", "assistant", "match", "turn-1", 1),
                        MessageUi("after", "assistant", "match", "turn-1", 4),
                    ),
                tools =
                    listOf("later" to 3L, "earlier" to 2L).map { (id, sequence) ->
                        ToolTimelineRow(
                            "turn-1",
                            id,
                            "read",
                            "match",
                            "completed",
                            null,
                            null,
                            position =
                                com.hilex.feature.conversation.presentation
                                    .ToolTimelinePosition(sequence, 0),
                        )
                    },
            )
        val matches = findMatches("match", conversationTimelineProjection(screen))
        val expected = listOf("before", "tool-6:turn-1earlier", "tool-6:turn-1later", "after")
        assertEquals(expected, matches.map { it.targetId })
        assertEquals(listOf(0, 1, 2, 3), matches.map { it.listIndex })
    }

    @Test fun projectedIndicesFollowRecoveryGroupsAndCurrentTurn() {
        val past = TurnUi("past", TurnState.FAILED, null, "failed", true)
        val current = TurnUi("current", TurnState.RECEIVING_MODEL, "match stream", null, false)
        val summary =
            recoverySummary(RecoveryFacts("FAILED", null, emptyList(), false, false, null, false, false, emptyList()))
        val panel = TurnRecoveryPanelUi(past.id, "FAILED", summary, true, null, null)
        val tool =
            ToolTimelineRow(
                "past",
                "a",
                "read",
                "match",
                "done",
                null,
                null,
                state = ToolCallState.COMPLETED,
                position = ToolTimelinePosition(1, 0),
            )
        val screen =
            createScreen(
                messages = listOf(MessageUi("answer", "assistant", "match answer", current.id, 7)),
                tools = listOf(tool, tool.copy(callId = "b", position = ToolTimelinePosition(1, 1))),
            ).copy(
                turns = listOf(past, current),
                activeTurn = current,
                hasOlderMessages = true,
                hasNewerMessages = true,
                subscriptionRecoveries = listOf(SubscriptionRecoveryUi(past.id, "request")),
                recoveryPanels =
                    mapOf(past.id to panel),
            )
        assertStreamingPositions(screen)
        val failed = current.copy(state = TurnState.FAILED, errorLabel = "error")
        val updated =
            conversationTimelineProjection(
                screen.copy(
                    activeTurn = failed,
                    hasOlderMessages = false,
                    messages = listOf(screen.messages.single().copy(content = "updated")),
                    recoveryPanels = mapOf(current.id to panel.copy(turnId = current.id)),
                ),
            )
        assertEquals(listOf("answer", "turn-error", "recovery-current"), updated.rows.takeLast(3).map { it.key })
        assertEquals(4, updated.messageIndices["answer"])
        assertEquals(listOf(1, 1), findMatches("match", updated).map { it.listIndex })
        assertEquals(4, findMatches("updated", updated).single().listIndex)
    }

    private fun assertStreamingPositions(screen: ChatScreenState) {
        val projection = conversationTimelineProjection(screen)
        assertEquals(
            listOf(
                "older-messages",
                "latest-messages",
                "group-tool-4:pasta",
                "operations-past",
                "error-past",
                "recovery-past",
                "answer",
                "live-process-current",
                "streaming-current-0",
            ),
            projection.rows.map { it.key },
        )
        assertEquals(6, projection.messageIndices["answer"])
        assertNull(projection.messageIndices["missing"])
        val matches = findMatches("match", projection)
        val targets = listOf("tool-4:pasta", "tool-4:pastb", "answer", "streaming-current-0")
        assertEquals(targets, matches.map { it.targetId })
        assertEquals(listOf(2, 2, 6, 8), matches.map { it.listIndex })
    }

    private fun createScreen(
        messages: List<MessageUi> = emptyList(),
        tools: List<ToolTimelineRow> = emptyList(),
    ) = ChatScreenState(
        sessions = emptyList(),
        openSessionId = "session-1",
        selectedModel = null,
        messages = messages,
        toolTimeline = tools,
        activeTurn = null,
        pendingDisclosure = null,
        blockedReason = null,
        retryTargetTurnId = null,
        turns = listOf(TurnUi("turn-1", TurnState.COMPLETED, null, null, false)),
    )

    @Test
    fun emptyConversationReturnsNoMatches() {
        val screen = createScreen()
        val matches = findMatches("test", conversationTimelineProjection(screen))
        assertEquals(0, matches.size)
    }

    @Test
    fun matchesUserAndAssistantMessagesCaseInsensitively() {
        val screen =
            createScreen(
                messages =
                    listOf(
                        MessageUi("m1", "user", "How to use Kotlin Coroutines?", turnId = "turn-1"),
                        MessageUi("m2", "assistant", "Kotlin Coroutines provide async programming.", turnId = "turn-1"),
                    ),
            )

        val matches = findMatches("coroutines", conversationTimelineProjection(screen))
        assertEquals(2, matches.size)
        assertEquals("m1", matches[0].targetId)
        assertEquals("m2", matches[1].targetId)
    }

    @Test
    fun matchesToolExecutionRows() {
        val screen =
            createScreen(
                messages =
                    listOf(
                        MessageUi("m1", "user", "Read this file", turnId = "turn-1"),
                        MessageUi("m2", "assistant", "I read the file.", turnId = "turn-1"),
                    ),
                tools =
                    listOf(
                        ToolTimelineRow(
                            turnId = "turn-1",
                            callId = "call-1",
                            toolName = "files.read",
                            requestSummary = "{\"path\": \"main.kt\"}",
                            stateLabel = "Completed",
                            resultSummary = "file content",
                            card = null,
                        ),
                    ),
            )

        val matches = findMatches("main.kt", conversationTimelineProjection(screen))
        assertEquals(1, matches.size)
        assertEquals("tool-6:turn-1call-1", matches[0].targetId)
    }

    @Test
    fun controllerNavigationCyclesThroughMatches() {
        val screen =
            createScreen(
                messages =
                    listOf(
                        MessageUi("m1", "user", "match one", turnId = "turn-1"),
                        MessageUi("m2", "assistant", "match two", turnId = "turn-1"),
                        MessageUi("m3", "assistant", "match three", turnId = "turn-1"),
                    ),
            )

        val controller = ConversationSearchController()
        controller.onQueryChange("match", conversationTimelineProjection(screen))

        assertEquals(3, controller.matches.size)
        assertEquals(0, controller.currentMatchIndex)
        assertEquals("m1", controller.currentMatch?.targetId)

        // Next
        controller.nextMatch()
        assertEquals(1, controller.currentMatchIndex)
        assertEquals("m2", controller.currentMatch?.targetId)

        controller.nextMatch()
        assertEquals(2, controller.currentMatchIndex)
        assertEquals("m3", controller.currentMatch?.targetId)

        // Wrap next to 0
        controller.nextMatch()
        assertEquals(0, controller.currentMatchIndex)
        assertEquals("m1", controller.currentMatch?.targetId)

        // Wrap prev to 2
        controller.prevMatch()
        assertEquals(2, controller.currentMatchIndex)
        assertEquals("m3", controller.currentMatch?.targetId)

        // Clear
        controller.clear()
        assertEquals("", controller.query)
        assertEquals(0, controller.matches.size)
        assertNull(controller.currentMatch)
    }
}
