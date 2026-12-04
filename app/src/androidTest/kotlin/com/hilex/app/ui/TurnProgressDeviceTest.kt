package com.hilex.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.presentation.ToolTimelineRow
import com.hilex.feature.conversation.presentation.TurnProgressLabel
import org.junit.Rule
import org.junit.Test
import com.hilex.feature.conversation.R as ConversationR

class TurnProgressDeviceTest {
    private val state = mutableStateOf(TurnState.WAITING_MODEL)
    private val timeline = mutableStateOf(emptyList<ToolTimelineRow>())

    @get:Rule val compose =
        createAndroidComposeRule<LocalizedComposeActivity>().also {
            LocalizedComposeActivity.content =
                { MaterialTheme { TurnProgressLabel(state.value, "active", timeline.value) } }
        }

    @Test fun approvalExecutionAndCancellationShowTheirOwnProgress() {
        assertLabel(ConversationR.string.chat_waiting_model)
        compose.runOnIdle {
            state.value = TurnState.RUNNING_TOOL
            timeline.value = listOf(read.copy(state = ToolCallState.AWAITING_APPROVAL), read.copy(callId = "other"))
        }
        assertLabel(ConversationR.string.chat_waiting_approval)
        compose.runOnIdle { timeline.value = emptyList() }
        assertLabel(ConversationR.string.chat_preparing)
        compose.runOnIdle { state.value = TurnState.RECORDING_TOOL_RESULT }
        assertLabel(ConversationR.string.chat_recording_result)
        compose.runOnIdle {
            state.value = TurnState.CANCELLING
            timeline.value = listOf(read.copy(state = ToolCallState.AWAITING_APPROVAL), read.copy(callId = "other"))
        }
        assertLabel(ConversationR.string.chat_cancelling)
        compose.runOnIdle { state.value = TurnState.CANCELLED }
        assertLabel(ConversationR.string.chat_cancelled)
        compose.runOnIdle { state.value = TurnState.COMPLETED }
        compose.onNodeWithTag("chat-turn-progress").assertDoesNotExist()
    }

    @Test fun runningCallsShowOnlyCurrentActionsAndDoNotAnnounceElapsedTime() {
        val inactive =
            listOf(
                read.copy(turnId = "old", state = ToolCallState.AWAITING_APPROVAL),
                read.copy(turnId = "old"),
                read.copy(callId = "queued", state = ToolCallState.PENDING),
                read.copy(callId = "settled", state = ToolCallState.COMPLETED),
            )
        compose.runOnIdle {
            state.value = TurnState.RUNNING_TOOL
            timeline.value = inactive + read
        }
        val action = compose.activity.getString(ConversationR.string.tool_purpose_read) + " · report.txt"
        assertText(action)
        compose.runOnIdle { timeline.value = inactive + read.copy(durationMs = 5_000) }
        assertText(action)
        compose.runOnIdle { timeline.value = inactive + read + read.copy(callId = "second") }
        assertText(compose.activity.getString(ConversationR.string.chat_running_tool_count, 2))
        compose.runOnIdle { timeline.value = inactive }
        assertLabel(ConversationR.string.chat_preparing)
        compose.runOnIdle { timeline.value = listOf(read.copy(state = ToolCallState.COMPLETED)) }
        assertLabel(ConversationR.string.chat_recording_result)
        compose.runOnIdle { state.value = TurnState.WAITING_MODEL }
        assertLabel(ConversationR.string.chat_waiting_model)
        compose.runOnIdle { state.value = TurnState.RECEIVING_MODEL }
        assertLabel(ConversationR.string.chat_receiving_model)
        compose.runOnIdle { state.value = TurnState.NEEDS_REVIEW }
        assertLabel(ConversationR.string.tasks_state_needs_review)
        compose.runOnIdle { state.value = TurnState.INTERRUPTED }
        assertLabel(ConversationR.string.chat_interrupted)
    }

    private val read =
        ToolTimelineRow(
            turnId = "active",
            callId = "read",
            toolName = "read",
            requestSummary = """{"path":"/work/report.txt"}""",
            stateLabel = "",
            resultSummary = null,
            card = null,
            state = ToolCallState.RUNNING,
        )

    private fun assertLabel(resource: Int) = assertText(compose.activity.getString(resource))

    private fun assertText(expected: String) {
        compose
            .onNodeWithTag("chat-turn-progress")
            .assertIsDisplayed()
            .assertTextEquals(expected)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
