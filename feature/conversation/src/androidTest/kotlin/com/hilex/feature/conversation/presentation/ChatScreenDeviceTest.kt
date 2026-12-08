package com.hilex.feature.conversation.presentation

import android.content.Context
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.hilex.core.agent.RunControlConfig
import com.hilex.core.agent.TurnBudgetBounds
import com.hilex.core.model.AgentMode
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Exercises the feature's real screen, including its default slots, without an App graph. */
class ChatScreenDeviceTest : ConversationDeviceTestFixture() {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val screen = mutableStateOf(conversationScreenFixture())
    private val input = mutableStateOf("Keep this unsent draft")
    private var sends = 0
    private var newSessions = 0

    @Test fun unavailableModelOpensPickerWithoutReplacingHistoryOrDraft() {
        val historical =
            conversationScreenFixture().copy(
                isDraft = false,
                selectedModel = SelectedModelUi("cloud", "retired-model"),
                messages = listOf(MessageUi("history", "assistant", "Keep the previous answer")),
                modelBindingIssue = ProviderBindingIssue.MODEL_UNAVAILABLE,
            )
        screen.value = historical
        render()
        compose.onNodeWithTag("replace-unavailable-model").assertIsDisplayed().performClick()
        compose.onNodeWithTag("chat-model-list").assertIsDisplayed()
        compose.onNodeWithTag("chat-model-picker-cancel").performClick()
        compose.onNodeWithTag("chat-input").assertTextEquals("Keep this unsent draft")
        compose.runOnIdle {
            assertEquals(historical, screen.value)
            assertEquals(0, sends)
            assertEquals(0, newSessions)
            screen.value = historical.copy(modelBindingIssue = null)
        }
        compose.onNodeWithTag("replace-unavailable-model").assertDoesNotExist()
        compose.onNodeWithTag("model-binding-issue").assertDoesNotExist()
    }

    @Test fun defaultScreenKeepsSecondarySurfacesClosedAndDetailsCanBeDismissedRepeatedly() {
        render()
        compose.onNodeWithTag("chat-header").assertIsDisplayed()
        compose.onNodeWithTag("chat-composer").assertIsDisplayed()
        compose.onNodeWithTag("chat-empty-hint").assertTextEquals(context.getString(R.string.chat_empty_unbound))
        compose.onNodeWithTag("chat-model-list").assertDoesNotExist()
        compose.onNodeWithTag("chat-conversation-details-sheet").assertDoesNotExist()
        compose.onNodeWithTag("session-settings-open").assertDoesNotExist()
        compose.onNodeWithTag("background-tasks-open").assertDoesNotExist()
        repeat(2) {
            compose.onNodeWithTag("chat-conversation-details").performClick()
            compose.onNodeWithTag("session-settings-open").assertIsDisplayed()
            compose.onNodeWithTag("background-tasks-open").assertIsDisplayed()
            compose.onNodeWithTag("session-rename-open").assertIsDisplayed()
            compose.onNodeWithTag("chat-conversation-details-close").performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithTag("chat-conversation-details-sheet").fetchSemanticsNodes().isEmpty()
            }
        }
        compose.onNodeWithTag("chat-input").assertTextEquals("Keep this unsent draft")
        compose.runOnIdle {
            assertEquals(0, sends)
            assertEquals(0, newSessions)
        }
    }

    @Test fun missingModelNeverSendsAndBothPickerEntriesUseTheRealEmptyPicker() {
        render()
        compose.onNodeWithTag("chat-send").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(0, sends) }
        listOf("starter-choose-model", "chat-model-menu").forEach { entry ->
            compose.onNodeWithTag(entry).assertIsDisplayed().performClick()
            compose.onNodeWithTag("chat-model-list").assertIsDisplayed()
            compose.onNodeWithTag("chat-model-empty").assertIsDisplayed()
            compose.onNodeWithTag("chat-model-picker-save").assertIsNotEnabled()
            compose.onNodeWithTag("chat-model-picker-cancel").performClick()
            compose.onNodeWithTag("chat-model-list").assertDoesNotExist()
            compose.onNodeWithTag("chat-input").assertTextEquals("Keep this unsent draft")
        }
        compose.runOnIdle { assertEquals(0, sends) }
    }

    @Test fun switchingSessionsClosesTheOpenModelPickerWithoutChangingEitherDraft() {
        render()
        compose.onNodeWithTag("chat-model-menu").performClick()
        compose.onNodeWithTag("chat-model-list").assertIsDisplayed()
        compose.runOnIdle {
            screen.value = conversationScreenFixture("another-session")
            input.value = "Other session draft"
        }
        compose.onNodeWithTag("chat-model-list").assertDoesNotExist()
        compose.onNodeWithTag("chat-input").assertTextEquals("Other session draft")
        compose.runOnIdle {
            screen.value = conversationScreenFixture()
            input.value = "Keep this unsent draft"
        }
        compose.onNodeWithTag("chat-model-list").assertDoesNotExist()
        compose.onNodeWithTag("chat-input").assertTextEquals("Keep this unsent draft")
        compose.runOnIdle { assertEquals(0, sends) }
    }

    @Test fun streamingUpdatesTheVisibleReplyAndKeepsActionsWithTheirModelStep() {
        val turn = TurnUi("active", TurnState.RECEIVING_MODEL, "first chunk", null, false)
        screen.value = conversationScreenFixture().copy(activeTurn = turn)
        render()
        compose.onNodeWithTag("chat-message-toggle-streaming").performClick()
        compose.onNodeWithTag("chat-copy-streaming").assertIsDisplayed()
        compose.runOnIdle { screen.value = screen.value.copy(activeTurn = turn.copy(streamingText = "second chunk")) }
        compose.onNodeWithText("second chunk").assertIsDisplayed()
        compose.onNodeWithTag("chat-copy-streaming").assertIsDisplayed()
        compose.runOnIdle {
            screen.value = screen.value.copy(activeTurn = turn.copy(modelStep = 1, streamingText = "next reply"))
        }
        compose.onNodeWithText("next reply").assertIsDisplayed()
        compose.onNodeWithTag("chat-copy-streaming").assertDoesNotExist()
    }

    @Test fun switchingFromDraftToLongHistoryMeasuresTheLatestMessagesFirst() {
        val placed = mutableSetOf<String>()
        render { message ->
            Spacer(Modifier.onPlaced { placed.add(message.id) })
        }
        compose.onNodeWithTag("chat-empty-hint").assertIsDisplayed()
        compose.runOnIdle {
            screen.value =
                conversationScreenFixture("history").copy(
                    messages = (1..100).map { MessageUi("m-$it", "user", "Message $it", sequence = it.toLong()) },
                )
        }
        compose.onNodeWithTag("chat-timeline-end").assertIsDisplayed()
        compose.runOnIdle {
            assertTrue("Latest message was never placed", "m-100" in placed)
            assertFalse("The first history row was placed before the jump to latest", "m-1" in placed)
        }
    }

    private fun render(reference: @Composable (MessageUi) -> Unit = {}) {
        compose.setContent {
            MaterialTheme {
                ChatScreen(
                    screen = screen.value,
                    messageReferenceContent = reference,
                    runControl = RunControlConfig(AgentMode.CHAT, false, TurnBudgetBounds.DEFAULT),
                    input = input.value,
                    onInput = { input.value = it },
                    bindableProviders = emptyList(),
                    intents = conversationIntentsFixture(onSend = { sends++ }, onNew = { newSessions++ }),
                    composerAvailability = ComposerAvailability(modelSelected = false),
                )
            }
        }
    }
}

internal fun conversationScreenFixture(sessionId: String = "session") =
    ChatScreenState(
        sessions = emptyList(),
        openSessionId = sessionId,
        selectedModel = null,
        messages = emptyList(),
        toolTimeline = emptyList(),
        activeTurn = null,
        pendingDisclosure = null,
        blockedReason = null,
        retryTargetTurnId = null,
        isDraft = true,
    )

internal fun conversationIntentsFixture(
    onSend: () -> Unit = {},
    onNew: () -> Unit = {},
) = ConversationIntents(
    onSend = onSend,
    onStop = {},
    onDismissBlocked = {},
    onApproveApproval = {},
    onDenyApproval = {},
    onStageAttachment = {},
    onRemoveAttachment = {},
    onSetMode = {},
    onNew = onNew,
)
