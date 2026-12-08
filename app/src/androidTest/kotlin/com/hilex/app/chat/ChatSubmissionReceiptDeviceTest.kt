package com.hilex.app.chat

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import com.hilex.app.MainActivity
import com.hilex.app.R
import com.hilex.app.infrastructure.conversation.toSubmission
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.test.TransferTestDocumentsProvider
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.feature.conversation.input.ChatSubmissionReceipt
import com.hilex.feature.conversation.presentation.ChatSubmissionErrorMapper
import com.hilex.provider.api.ProbeOutcome
import com.hilex.tools.framework.ToolRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import com.hilex.feature.conversation.R as ConversationR

class ChatSubmissionReceiptDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun immediateSendWaitsForEarlierModeAndBudgetEdits() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port)
                try {
                    repeat(5) { index ->
                        val session = chat.createSession("Ordered send $index", provider, "fixture-model-a")
                        try {
                            chat.openSession(session)
                            val budgets =
                                com.hilex.core.model
                                    .TurnBudgets(maxOutputTokens = 4096)
                            chat.setMode(com.hilex.core.model.AgentMode.PLAN)
                            chat.setTurnBudgets(budgets)
                            val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), "Echo probe.")
                            // No waiting for UI/Room between edits and Send: user action order is the contract.
                            val receipt = chat.sendSubmission(request).await()
                            assertTrue(receipt.toString(), receipt.outcome is ChatSubmissionOutcome.Accepted)
                            val input = requireNotNull(container.storage.sessionInputs.get(request.clientRequestId))
                            assertEquals("PLAN", input.configuration.mode)
                            assertNotNull(input.consumedTurnId)
                            assertEquals(
                                budgets,
                                container.storage.sessionRunControls
                                    .forSession(session)
                                    ?.budgets,
                            )
                        } finally {
                            chat.stop()
                            compose.waitUntil(10_000) { !chat.screen.value.isSending }
                            chat.closeSession()
                            container.storage.sessions.archive(session, System.currentTimeMillis())
                        }
                    }
                } finally {
                    container.providerService.delete(provider)
                }
            }
        }

    @Test
    fun unverifiedProviderRejectsSubmissionWithoutConsumingSavedDraft() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port, verify = false)
                val session = UUID.randomUUID().toString()
                storage.sessions.create(session, "Unverified provider draft", provider, "fixture-model-a", 1)
                try {
                    chat.openSession(session)
                    val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), "Keep this request")
                    assertTrue(chat.saveComposerDraft(request))
                    val receipt = chat.sendSubmission(request).await()
                    assertEquals(
                        ChatSubmissionOutcome.Rejected(
                            compose.activity.getString(ConversationR.string.chat_blocked_provider_untested),
                        ),
                        receipt.outcome,
                    )
                    assertEquals(request, chat.loadComposerDraft(session))
                    assertTrue(storage.turns.listBySession(session).isEmpty())
                } finally {
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(provider)
                }
            }
        }

    @Test
    fun emptyInputRejectsSubmissionWithoutConsumingSavedDraft() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val session = UUID.randomUUID().toString()
            val provider = createProvider(1, verify = false)
            container.storage.sessions.create(session, "Invalid input draft", provider, "fixture-model-a", 1)
            try {
                chat.openSession(session)
                val request = ChatSubmission(session, 0, UUID.randomUUID().toString(), "   ")
                assertTrue(chat.saveComposerDraft(request))
                assertEquals(
                    ChatSubmissionOutcome.Rejected("INVALID_INPUT"),
                    chat.sendSubmission(request).await().outcome,
                )
                assertEquals(request, chat.loadComposerDraft(session))
                assertTrue(
                    container.storage.turns
                        .listBySession(session)
                        .isEmpty(),
                )
            } finally {
                chat.closeSession()
                container.storage.sessions.archive(session, System.currentTimeMillis())
                container.providerService.delete(provider)
            }
        }

    @Test
    fun switchingToANewConversationSavesThePreviousComposerBeforeNavigation() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            compose.waitUntil(10_000) { chat.screen.value.isDraft }
            val session = requireNotNull(chat.screen.value.openSessionId)
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().singleOrNull()?.let {
                    it.config.getOrNull(SemanticsProperties.Disabled) == null
                } == true
            }
            compose.onNodeWithTag("chat-input").performTextInput("Keep this new draft")
            compose.onNodeWithTag("chat-input").assertTextEquals("Keep this new draft")
            assertEquals("Input must remain bound to the selected session", session, chat.screen.value.openSessionId)
            compose.onNodeWithTag("chat-new-session").performClick()
            compose.waitUntil(10_000) {
                chat.screen.value.isDraft && chat.screen.value.openSessionId != session
            }
            assertEquals("Keep this new draft", chat.loadComposerDraft(session)?.text)
            assertTrue(
                container.storage.turns
                    .listBySession(session)
                    .isEmpty(),
            )
            chat.openSession(session)
            compose.waitUntil(10_000) {
                compose
                    .onAllNodesWithTag("chat-input")
                    .fetchSemanticsNodes()
                    .singleOrNull()
                    ?.config
                    ?.getOrNull(SemanticsProperties.EditableText)
                    ?.text == "Keep this new draft"
            }
            compose.onNodeWithTag("chat-input").assertTextEquals("Keep this new draft")
            chat.closeSession()
            container.storage.sessions.archive(session, System.currentTimeMillis())
        }

    @Test
    fun unselectedModelBlocksBeforeSubmissionAndPreservesComposerInput(): Unit =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            // Create session with no provider bound (providerId = null)
            val sessionId = UUID.randomUUID().toString()
            storage.sessions.create(sessionId, "Unbound session", null, null, 1)
            try {
                chat.openSession(sessionId)
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == sessionId }

                compose.onNodeWithTag("chat-input").performTextInput("Draft text to preserve")
                compose.onNodeWithTag("chat-send").assertIsEnabled().performClick()
                compose.onNodeWithTag("chat-send-status").assertDoesNotExist()
                compose.onNodeWithTag("chat-select-model-reminder").assertDoesNotExist()
                compose.onNodeWithTag("chat-input").assertTextEquals("Draft text to preserve")
                assertNull(chat.screen.value.blockedReason)
                assertTrue(storage.turns.listBySession(sessionId).isEmpty())
                assertNull(storage.messages.latestUser(sessionId))
                // A stale or non-UI caller still receives a precise reason, without materializing a Turn.
                val request = ChatSubmission(sessionId, 1, UUID.randomUUID().toString(), "Draft text to preserve")
                val outcome = chat.sendSubmission(request).await().outcome
                assertEquals(ChatSubmissionOutcome.Rejected("NO_MODEL_SELECTED"), outcome)
                assertEquals(
                    ConversationR.string.chat_model_required_before_send,
                    ChatSubmissionErrorMapper.stringResFor("NO_MODEL_SELECTED"),
                )
                assertTrue(storage.turns.listBySession(sessionId).isEmpty())
                compose.onNodeWithTag("chat-model-menu").performClick()
                compose.onNodeWithTag("chat-model-search").assertIsDisplayed()
            } finally {
                chat.closeSession()
                storage.sessions.archive(sessionId, System.currentTimeMillis())
            }
        }

    @Test
    fun acceptedSubmissionClearsComposerAndAcknowledgesDraft() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val providerId = createProvider(server.port)
                val session = chat.createSession("Accepted receipt session", providerId, "fixture-model-a")
                try {
                    chat.openSession(session)
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }

                    compose.onNodeWithTag("chat-input").performTextInput("Hello Assistant")
                    // Two immediate activations of the same UI action keep one immutable intent.
                    compose.onNodeWithTag("chat-send").performSemanticsAction(SemanticsActions.OnClick) { click ->
                        click()
                        click()
                    }

                    // Wait for accepted turn and input cleared
                    compose.waitUntil(10_000) {
                        chat.screen.value.activeTurn != null &&
                            chat.screen.value.messages
                                .any { it.role == "user" }
                    }

                    // On Accepted, the screen input should be cleared
                    compose.waitUntil(10_000) {
                        compose
                            .onNodeWithTag("chat-input")
                            .fetchSemanticsNode()
                            .config[SemanticsProperties.EditableText]
                            .text
                            .isEmpty()
                    }
                    compose.onNodeWithTag("chat-input").assert(
                        SemanticsMatcher("editable text is empty") {
                            it.config.getOrNull(SemanticsProperties.EditableText)?.text == ""
                        },
                    )
                    // The per-session input file should be acknowledged and cleared
                    compose.waitUntil(10_000) {
                        storage.composerDrafts.get(session) == null
                    }
                    assertNull(storage.composerDrafts.get(session))
                    assertEquals(1, storage.turns.listBySession(session).size)
                } finally {
                    storage.turns.listBySession(session).forEach { chat.stopTurn(it.id) }
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(providerId)
                }
            }
        }

    @Test
    fun sessionSwitchDoesNotClearDifferentSessionOnLateReceipt() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val sessionA = UUID.randomUUID().toString()
            val sessionB = UUID.randomUUID().toString()
            storage.sessions.create(sessionA, "Session A", null, null, 1)
            storage.sessions.create(sessionB, "Session B", null, null, 2)
            try {
                // Draft in A
                val draftA = ChatSubmission(sessionA, 0L, "req-a", "Draft in session A")
                assertTrue(chat.saveComposerDraft(draftA))

                // Draft in B
                val draftB = ChatSubmission(sessionB, 0L, "req-b", "Draft in session B")
                assertTrue(chat.saveComposerDraft(draftB))

                // Open B
                chat.openSession(sessionB)
                val loadedB = chat.loadComposerDraft(sessionB)
                assertEquals("Draft in session B", loadedB?.text)

                // Suppose receipt for A arrives as accepted for turn-a
                val receiptA = ChatSubmissionReceipt(draftA, ChatSubmissionOutcome.Accepted("turn-a"))
                assertFalse(chat.acknowledgeSubmission(receiptA))

                // B's draft is untouched
                val currentB = storage.composerDrafts.get(sessionB)?.toSubmission()
                assertEquals(draftB, currentB)
            } finally {
                chat.closeSession()
                storage.sessions.archive(sessionA, System.currentTimeMillis())
                storage.sessions.archive(sessionB, System.currentTimeMillis())
            }
        }

    @Test
    fun editedDraftDoesNotClearOnStaleReceipt() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val session = UUID.randomUUID().toString()
            storage.sessions.create(session, "Session Edit", null, null, 1)
            try {
                val draftV0 = ChatSubmission(session, 0L, "req-v0", "Initial draft")
                assertTrue(chat.saveComposerDraft(draftV0))

                // Edit to v1
                val draftV1 = ChatSubmission(session, 1L, "req-v1", "Edited draft")
                assertTrue(chat.saveComposerDraft(draftV1))

                // Stale v0 receipt arrives
                val receiptV0 = ChatSubmissionReceipt(draftV0, ChatSubmissionOutcome.Accepted("turn-v0"))
                assertFalse(chat.acknowledgeSubmission(receiptV0))

                // v1 draft remains intact
                val current = storage.composerDrafts.get(session)?.toSubmission()
                assertEquals(draftV1, current)
            } finally {
                storage.sessions.archive(session, System.currentTimeMillis())
            }
        }

    @Test
    fun duplicateSubmissionDeduplicatesWithoutStartingSecondTurn() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val providerId = createProvider(server.port)
                val session = chat.createSession("Dedup session", providerId, "fixture-model-a")
                try {
                    chat.openSession(session)
                    val reqId = UUID.randomUUID().toString()
                    val submission = ChatSubmission(session, 0L, reqId, "Dedup message")

                    val receipt1 = chat.sendSubmission(submission).await()
                    val turn1 = compose.awaitAdmittedTurn(receipt1)

                    // Second send with same snapshot
                    val receipt2 = chat.sendSubmission(submission).await()
                    val turn2 = compose.awaitAdmittedTurn(receipt2)

                    assertEquals(turn1, turn2)
                    assertEquals(1, storage.turns.listBySession(session).size)
                } finally {
                    storage.turns.listBySession(session).forEach { chat.stopTurn(it.id) }
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(providerId)
                }
            }
        }

    @Test
    fun regenerateButtonUsesBackgroundStorageAndRetainsOneUserMessage() =
        runBlocking {
            compose.resetDeterministicUiState()
            val chat = compose.container().chatService
            val storage = compose.container().storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port)
                // Provider probing is complete; ordinary answers must not replay the probe's echo call.
                server.forceTextResponses = true
                val session = chat.createSession("Regenerate UI", provider, "fixture-model-a")
                try {
                    compose.runOnUiThread { chat.openSession(session) }
                    compose.waitUntil(
                        10_000,
                    ) { chat.screen.value.openSessionId == session && !chat.screen.value.isDraft }
                    // This ordinary-answer fixture owns its session budget, independent of saved AVD defaults.
                    chat.setTurnBudgets(com.hilex.core.agent.TurnBudgetBounds.DEFAULT)
                    compose.onNodeWithTag("chat-input").performTextInput("Reply briefly")
                    compose.onNodeWithTag("chat-input").assertTextEquals("Reply briefly")
                    compose.onNodeWithTag("chat-send").performClick()
                    awaitRegenerateAnswer(session)
                    val answer =
                        chat.screen.value.messages
                            .last { it.role == "assistant" }
                            .id
                    compose
                        .onNodeWithTag(
                            "chat-timeline",
                        ).performScrollToNode(hasTestTag("chat-message-toggle-$answer"))
                    compose.onNodeWithTag("chat-message-toggle-$answer").performClick()
                    compose.onNodeWithTag("chat-regenerate-$answer").performClick()
                    awaitRegenerateAnswer(session, answer)
                    val turns = storage.turns.listBySession(session)
                    assertEquals(2, turns.size)
                    assertTrue(
                        "Regenerate states=${turns.map { it.state to it.errorCode }}, " +
                            "output=${storage.sessionRunControls.forSession(session)?.budgets?.maxOutputTokens}",
                        turns.all { it.state == "COMPLETED" },
                    )
                    assertNotNull(storage.messages.resolve(answer).supersededBy)
                    assertEquals(1, storage.messages.listBySession(session).count { it.role == "USER" })
                } finally {
                    chat.stop()
                    chat.closeSession()
                    compose.container().providerService.delete(provider)
                }
            }
        }

    @Test
    @Suppress("LongMethod") // Executor proposal, session boundary, visible confirmation and atomic rejection.
    fun settingsInspectionCannotMutateAndApplyRejectsStaleExecution() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port)
                val session = chat.createSession("Settings proposal", provider, "fixture-model-a")
                try {
                    compose.runOnUiThread { chat.openSession(session) }
                    compose.waitUntil(
                        10_000,
                    ) { chat.screen.value.openSessionId == session && !chat.screen.value.isDraft }
                    val before = chat.runControl.value.mode
                    val profileBefore = container.profileStore.profile
                    val invalidInspection =
                        buildJsonObject {
                            put("action", "propose")
                            put("mode", "PLAN")
                            put("reasoning", "OFF")
                            put("providerId", provider)
                        }
                    val registry =
                        com.hilex.tools.framework
                            .ToolRegistry()
                    com.hilex.app.settings.HelixSettingsTool
                        .register(registry) { container }
                    val executor =
                        registry.executor(
                            com.hilex.core.model
                                .ToolName("settings_inspect"),
                            com.hilex.core.model
                                .ToolVersion(1),
                        )
                    val call =
                        com.hilex.tools.framework.ExecutableToolCall(
                            "settings-test",
                            "settings_inspect",
                            "1",
                            invalidInspection,
                            com.hilex.core.model.ExecutionTargetType.LOCAL_ANDROID,
                            java.time.Instant
                                .now()
                                .plusSeconds(30),
                            object : com.hilex.core.model.CancelSignal {
                                override fun isCancelled() = false
                            },
                            session,
                        )
                    assertEquals(
                        com.hilex.tools.framework.ToolExecutorResult.TimedOut,
                        executor.execute(call.copy(deadline = java.time.Instant.EPOCH)),
                    )
                    assertTrue(executor.execute(call) is com.hilex.tools.framework.ToolExecutorResult.Failed)
                    assertEquals(before, chat.runControl.value.mode)
                    val applyExecutor =
                        registry.executor(
                            com.hilex.core.model
                                .ToolName("settings_apply"),
                            com.hilex.core.model
                                .ToolVersion(1),
                        )
                    val applyCall =
                        call.copy(
                            toolName = "settings_apply",
                            args = buildJsonObject { put("mode", "PLAN") },
                            turnId = "stale-turn",
                        )
                    assertTrue(applyExecutor.execute(applyCall) is com.hilex.tools.framework.ToolExecutorResult.Failed)
                    assertEquals(before, chat.runControl.value.mode)
                    assertFalse(
                        chat.applyUserSettings(
                            "different-session",
                            com.hilex.core.model.AgentMode.PLAN,
                            null,
                            null,
                            null,
                        ),
                    )
                    assertTrue(chat.applyUserSettings(session, com.hilex.core.model.AgentMode.PLAN, null, null, null))
                    assertEquals(com.hilex.core.model.AgentMode.PLAN, chat.runControl.value.mode)
                    assertFalse(chat.applyUserSettings(session, null, null, "missing-model", null))
                    assertEquals(com.hilex.core.model.AgentMode.PLAN, chat.runControl.value.mode)
                    assertEquals(profileBefore, container.profileStore.profile)
                } finally {
                    chat.closeSession()
                    container.providerService.delete(provider)
                }
            }
        }

    private fun awaitRegenerateAnswer(
        session: String,
        previous: String? = null,
    ) {
        val container = compose.container()
        runCatching {
            compose.waitUntil(15_000) {
                val screen = container.chatService.screen.value
                !screen.isSending && screen.messages.any { it.role == "assistant" && it.id != previous }
            }
        }.getOrElse { failure ->
            val screen = container.chatService.screen.value
            val turns =
                container.storage.turns
                    .listBySession(session)
                    .map { it.state }
            throw AssertionError(
                "Regenerate fixture: sessionMatches=${screen.openSessionId == session}, " +
                    "draft=${screen.isDraft}, preparing=${screen.preparingDraft}, sending=${screen.isSending}, " +
                    "blocked=${screen.blockedReason}, disclosure=${screen.pendingDisclosure != null}, turns=$turns",
                failure,
            )
        }
    }

    @Test fun questionCustomAnswerSurvivesReopenWithoutConsumingIndependentDraft() =
        verifyQuestionAnswer(switchBackToChoices = false)

    @Test fun questionMultiselectAfterCustomTextReachesModel() = verifyQuestionAnswer(switchBackToChoices = true)

    @Suppress("LongMethod") // Real question UI, independent composer and durable answer identity.
    private fun verifyQuestionAnswer(switchBackToChoices: Boolean) =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val questions = requireNotNull(container.userQuestions)
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(server.port)
                val session = chat.createSession("Question UI", provider, "fixture-model-a")
                val questionId = "question-ui-${UUID.randomUUID()}"
                container.storage.sessionPermissionConfigs.setForSession(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                server.forceTextResponses = true
                chat.openSession(session)
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session && !chat.screen.value.isDraft }
                chat.stageAttachment("content://${TransferTestDocumentsProvider.authority()}/document/honest")
                compose.waitUntil(10_000) { chat.currentStagedAttachmentIds(session).size == 1 }
                compose.onNodeWithTag("chat-input").performTextInput("Keep my independent draft")
                val ids = chat.currentStagedAttachmentIds(session)
                compose.onNodeWithTag("chat-new-session").performClick()
                compose.waitUntil(10_000) { chat.screen.value.isDraft && chat.screen.value.openSessionId != session }
                compose.waitUntil(10_000) {
                    compose.onAllNodesWithTag("chat-pending-remove-${ids.single()}").fetchSemanticsNodes().isEmpty()
                }
                compose.waitForIdle()
                val draft = requireNotNull(chat.loadComposerDraft(session))
                assertEquals("Keep my independent draft", draft.text)
                assertEquals(ids, draft.attachmentIds)
                try {
                    questions.offer(
                        questionId,
                        session,
                        null,
                        buildJsonObject {
                            put("question", "Which output format?")
                            put("multiple", switchBackToChoices)
                            put(
                                "options",
                                kotlinx.serialization.json.JsonArray(
                                    listOf(
                                        kotlinx.serialization.json.JsonPrimitive("PDF"),
                                        kotlinx.serialization.json.JsonPrimitive("Markdown"),
                                    ),
                                ),
                            )
                        },
                    )
                    chat.openSession(session)
                    compose.waitUntil(10_000) {
                        chat.screen.value.openSessionId == session && !chat.screen.value.isDraft
                    }
                    compose.waitUntil(10_000) {
                        compose.onAllNodesWithText("Which output format?").fetchSemanticsNodes().isNotEmpty()
                    }
                    assertEquals(ids, chat.loadComposerDraft(session)?.attachmentIds)
                    compose.onNodeWithText("Which output format?").assertIsDisplayed()
                    val pending = questions.pending(session).single()
                    compose.onNodeWithText("PDF").performClick()
                    compose
                        .onNodeWithText(compose.activity.getString(R.string.user_question_custom))
                        .performTextInput("Plain text please")
                    compose.onNodeWithText("PDF").assertIsNotSelected()
                    val value =
                        if (switchBackToChoices) {
                            compose.onNodeWithText("Markdown").performClick().assertIsSelected()
                            compose.onNodeWithText("PDF").performClick().assertIsSelected()
                            "PDF; Markdown"
                        } else {
                            "Plain text please"
                        }
                    val answerText = "Which output format?\n$value"
                    compose.onNodeWithText(compose.activity.getString(R.string.user_question_send)).performClick()
                    compose.waitUntil(15_000) {
                        val turnId =
                            container.storage.sessionInputs
                                .get("answer:$questionId")
                                ?.consumedTurnId
                        turnId != null &&
                            container.storage.turns
                                .resolve(turnId)
                                .state in setOf("COMPLETED", "FAILED", "CANCELLED")
                    }
                    val answer = requireNotNull(container.storage.sessionInputs.get("answer:$questionId"))
                    val turnId = requireNotNull(answer.consumedTurnId)
                    compose.waitUntil(15_000) {
                        container.storage.turns.listBySession(session).any {
                            it.id == turnId && it.state in setOf("COMPLETED", "FAILED", "CANCELLED")
                        }
                    }
                    val turn =
                        container.storage.turns
                            .listBySession(session)
                            .single { it.id == turnId }
                    assertEquals("Answer turn failed with ${turn.errorCode}", "COMPLETED", turn.state)
                    assertEquals(draft.text, chat.loadComposerDraft(session)?.text)
                    assertEquals(
                        answerText,
                        container.storage.sessionInputs.readText(answer),
                    )
                    assertTrue(questions.pending(session).isEmpty())
                    compose.onNodeWithTag("chat-input").assertTextEquals(draft.text)
                    compose.onNodeWithTag("chat-new-session").performClick()
                    compose.waitUntil(10_000) {
                        chat.screen.value.isDraft && chat.screen.value.openSessionId != session
                    }
                    // Let Compose switch buffers before reopening the original session from the service.
                    compose.waitUntil(10_000) {
                        val input = compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().singleOrNull()
                        input?.config?.getOrNull(SemanticsProperties.EditableText)?.text == ""
                    }
                    chat.openSession(session)
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                    assertTrue(questions.pending(session).isEmpty())
                    assertEquals(
                        1,
                        container.storage.turns
                            .listBySession(session)
                            .size,
                    )
                    val duplicate = UserQuestionService.AnswerDraft(custom = "duplicate")
                    val replayFailure = runCatching { questions.answer(pending, duplicate, chat) }.exceptionOrNull()
                    assertTrue(replayFailure is IllegalArgumentException)
                    val body = org.json.JSONObject(requireNotNull(server.lastChatRequest.get()))
                    val wire = body.getJSONArray("messages")
                    val user = (0 until wire.length()).map(wire::getJSONObject).last { it.getString("role") == "user" }
                    assertEquals(answerText, user.getString("content"))
                    val replay = ChatSubmission(session, 0, "answer:$questionId", answerText)
                    val repeated = chat.sendQuestionAnswer(replay).await()
                    val original = ChatSubmissionOutcome.Accepted(requireNotNull(answer.consumedTurnId))
                    assertEquals(original, repeated.outcome)
                    assertEquals(
                        1,
                        container.storage.turns
                            .listBySession(session)
                            .size,
                    )
                    val messages = container.storage.messages.listBySession(session)
                    val msg = messages.single { it.role == "USER" && it.turnId == answer.consumedTurnId }
                    assertEquals(answerText, container.storage.messages.readContentBounded(msg, 4096))
                    assertTrue(
                        container.storage.messageAttachments
                            .listByMessage(msg.id)
                            .isEmpty(),
                    )
                    assertEquals(ids, chat.loadComposerDraft(session)?.attachmentIds)
                    compose.waitUntil(10_000) { chat.currentStagedAttachmentIds(session) == ids }
                    assertEquals(draft.text, chat.loadComposerDraft(session)?.text)
                    val removeTag = "chat-pending-remove-${ids.single()}"
                    compose.waitUntil(10_000) { compose.onAllNodesWithTag(removeTag).fetchSemanticsNodes().size == 1 }
                    compose.onNodeWithTag(removeTag).performClick()
                    compose.waitUntil(10_000) { chat.currentStagedAttachmentIds(session).isEmpty() }
                    compose.onNodeWithTag("chat-new-session").performClick()
                    compose.waitUntil(10_000) {
                        chat.screen.value.isDraft && chat.screen.value.openSessionId != session
                    }
                    val cleared = requireNotNull(chat.loadComposerDraft(session))
                    assertEquals(draft.text, cleared.text)
                    assertTrue(cleared.attachmentIds.isEmpty())
                } finally {
                    container.storage.turns
                        .listBySession(session)
                        .forEach { chat.stopTurn(it.id) }
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    container.storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(provider)
                }
            }
        }

    private suspend fun createProvider(
        port: Int,
        verify: Boolean = true,
    ): String {
        val service = compose.container().providerService
        val id =
            service.create(
                ProviderDraft(
                    null,
                    "Submission receipt fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                    "fixture-model-a",
                    "{}",
                    false,
                ),
                null,
            )
        try {
            if (verify) check(service.runConnectionTest(id) is ProbeOutcome.Ok)
        } catch (failure: Throwable) {
            service.delete(id)
            throw failure
        }
        return id
    }
}
