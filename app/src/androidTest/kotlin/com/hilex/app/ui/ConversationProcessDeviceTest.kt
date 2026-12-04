package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.TurnBudgetBounds
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.presentation.ChatScreen
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ConversationIntents
import com.hilex.feature.conversation.presentation.MessagePresentation
import com.hilex.feature.conversation.presentation.MessageUi
import com.hilex.feature.conversation.presentation.ToolTimelinePosition
import com.hilex.feature.conversation.presentation.ToolTimelineRow
import com.hilex.feature.conversation.presentation.TurnUi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ConversationProcessDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val progress =
        MessageUi("note", "assistant", "Inspecting sample", "turn", 2, MessagePresentation.COMPLETED_PROGRESS)
    private val answer = MessageUi("answer", "assistant", "Verified answer", "turn", 6)

    @Test fun completedMixedProcessTogglesOriginalRowsAndKeepsAnswerVisible() {
        render(listOf(progress, answer), listOf(tool("read", 3)))
        val tag = "process-toggle-note"
        val toggle = compose.onNodeWithTag(tag)
        toggle.assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNode(
                hasAnyAncestor(hasTestTag(tag)) and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
                useUnmergedTree = true,
            ).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertEquals(1, layouts.single().lineCount)
        val note = compose.onNodeWithTag("chat-message-body-note", true)
        val row = compose.onNodeWithTag("tool-row-read", true)
        val finalText = compose.onNodeWithText(answer.content)
        note.assertDoesNotExist()
        row.assertDoesNotExist()
        finalText.assertIsDisplayed()
        toggle.performClick()
        note.assertIsDisplayed()
        row.assertIsDisplayed()
        toggle.performClick()
        note.assertDoesNotExist()
        row.assertDoesNotExist()
        finalText.assertIsDisplayed()
    }

    @Test fun searchRevealsOriginalMessageInToolFirstProcess() {
        render(listOf(progress, answer), listOf(tool("read", 1)))
        compose.onNodeWithTag("process-toggle-tool-4:turnread").assertIsDisplayed()
        compose.onNodeWithTag("chat-message-body-note", true).assertDoesNotExist()
        compose.onNodeWithTag("chat-search-toggle").performClick()
        compose.onNodeWithTag("chat-search-input").performTextReplacement(progress.content)
        compose.onNodeWithTag("chat-message-body-note", true).assertIsDisplayed()
    }

    @Test fun routineLiveProcessRefreshesOneRowAndRevealsDetailsOnDemand() {
        val running = tool("running", 3, ToolCallState.RUNNING)
        val screen =
            render(
                listOf(progress.copy(presentation = MessagePresentation.PROGRESS)),
                listOf(running),
                TurnState.RUNNING_TOOL,
                active = true,
            )
        val live = compose.onNodeWithTag("live-process-turn")
        val detail = compose.onNodeWithTag("tool-row-running", true)
        live.assertIsDisplayed()
        detail.assertDoesNotExist()
        live.performClick()
        detail.assertIsDisplayed()
        compose.onNodeWithText(progress.content).assertIsDisplayed()
        live.performClick()
        detail.assertDoesNotExist()
        val waiting = TurnUi("turn", TurnState.WAITING_MODEL, null, null, false)
        compose.runOnIdle {
            screen.value =
                screen.value.copy(
                    activeTurn = waiting,
                    turns = listOf(waiting),
                    toolTimeline = listOf(running.copy(state = ToolCallState.COMPLETED)),
                )
        }
        live.assertIsDisplayed()
        compose.onNodeWithTag("chat-turn-progress").assertDoesNotExist()
        detail.assertDoesNotExist()
    }

    @Test fun liveAttentionExposesApprovalAndUnknownWithoutOpeningDetails() {
        render(
            emptyList(),
            listOf(
                tool("unknown", 1, ToolCallState.NEEDS_REVIEW),
                tool("approval", 2, ToolCallState.AWAITING_APPROVAL),
            ),
            TurnState.RUNNING_TOOL,
            active = true,
        )
        compose.onNodeWithTag("live-process-turn").assertDoesNotExist()
        compose.onNodeWithTag("tool-row-unknown", true).assertIsDisplayed()
        compose.onNodeWithTag("tool-row-approval", true).assertIsDisplayed()
    }

    @Test fun nonCompletedHistoryKeepsTextAndToolVisible() {
        render(listOf(progress, answer), listOf(tool("read", 3)), TurnState.WAITING_MODEL)
        compose.onNodeWithTag("process-toggle-note").assertDoesNotExist()
        compose.onNodeWithText(progress.content).assertIsDisplayed()
        compose.onNodeWithTag("tool-row-read", true).assertIsDisplayed()
    }

    @Test fun completedWindowWithoutFinalAnswerKeepsOriginalRows() {
        render(listOf(progress), listOf(tool("read", 3)))
        compose.onNodeWithTag("process-toggle-note").assertDoesNotExist()
        compose.onNodeWithText(progress.content).assertIsDisplayed()
        compose.onNodeWithTag("tool-row-read", true).assertIsDisplayed()
    }

    @Test fun unknownAndApprovalRowsRemainOutsideCollapsedProcess() {
        render(
            listOf(progress, answer),
            listOf(
                tool("read", 1),
                tool("unknown", 3, ToolCallState.NEEDS_REVIEW),
                tool("approval", 4, ToolCallState.AWAITING_APPROVAL),
            ),
        )
        compose.onNodeWithTag("process-toggle-tool-4:turnread").assertIsDisplayed()
        compose.onNodeWithTag("tool-row-unknown", true).assertIsDisplayed()
        compose.onNodeWithTag("tool-row-approval", true).assertIsDisplayed()
        compose.onNodeWithText(answer.content).assertIsDisplayed()
    }

    @Test fun toolOnlyRunKeepsExistingToolGroup() {
        render(listOf(answer), listOf(tool("first", 1), tool("second", 3)))
        compose.onNodeWithTag("process-toggle-tool-4:turnfirst").assertDoesNotExist()
        compose.onNodeWithTag("tool-group-toggle-first").assertIsDisplayed().performClick()
        compose.onNodeWithTag("tool-row-second", true).assertIsDisplayed()
    }

    private fun tool(
        id: String,
        sequence: Long,
        state: ToolCallState = ToolCallState.COMPLETED,
    ) = ToolTimelineRow(
        "turn",
        id,
        "read",
        "{}",
        state.name,
        null,
        null,
        position = ToolTimelinePosition(sequence, 0),
        state = state,
    )

    private fun render(
        messages: List<MessageUi>,
        tools: List<ToolTimelineRow>,
        state: TurnState = TurnState.COMPLETED,
        active: Boolean = false,
    ): androidx.compose.runtime.MutableState<ChatScreenState> {
        val turn = TurnUi("turn", state, null, null, false)
        val screen =
            androidx.compose.runtime.mutableStateOf(
                ChatScreenState(
                    emptyList(),
                    "session",
                    null,
                    messages,
                    tools,
                    turn.takeIf { active },
                    null,
                    null,
                    null,
                    turns = listOf(turn),
                ),
            )
        val intents =
            ConversationIntents(
                {},
                {},
                onDismissBlocked = {},
                onApproveApproval = {},
                onDenyApproval = {},
                onStageAttachment = {},
                onRemoveAttachment = {},
                onSetMode = {},
            )
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    screen.value,
                    RunControlConfig(AgentMode.CHAT, false, TurnBudgetBounds.DEFAULT),
                    "",
                    {},
                    emptyList(),
                    intents,
                )
            }
        }
        return screen
    }
}
