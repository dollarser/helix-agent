package com.hilex.app.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.hilex.app.MainActivity
import com.hilex.app.agent.ContextCompaction
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.audit.clearSessionRunLog
import com.hilex.app.audit.runLog
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.infrastructure.agent.GoalTurnStart
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.sendTestMessage
import com.hilex.app.test.FixtureGoalRunCoordinator
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.GoalWakeReason
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.model.AgentMode
import com.hilex.core.model.Clock
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.SystemClock
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.ProviderContextSettings
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.UUID

class ChatCompactionFlowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun goalCapacityRecheckCountsRequirementsWithoutStartingATurn() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val providers = container.providerService
            val model = "fixture-model-a"
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider =
                    providers.create(
                        ProviderDraft(
                            null,
                            "Capacity repair",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            model,
                            "{}",
                            false,
                        ),
                        null,
                    )
                check(providers.runConnectionTest(provider) is ProbeOutcome.Ok)
                val session = chat.createSession("Capacity repair", provider, model)
                try {
                    chat.openSession(session)
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                    val (goal, turnId) = blockedGoalWithRequirements(session)
                    server.lastChatRequest.set(null)
                    val calls = storage.modelCalls.listByTurn(turnId)
                    val messages = storage.messages.listBySession(session)
                    providers.saveContextSettings(provider, model, ProviderContextSettings(manualWindow = 8192))
                    assertFalse(chat.recheckGoalBlocker(goal))
                    assertEquals("BLOCKED", storage.goals.resolve(goal).state)
                    providers.saveContextSettings(provider, model, ProviderContextSettings(manualWindow = 200_000))
                    assertEquals(200_000L, providers.contextSettings(provider, model).window)
                    assertTrue("Large-window recheck must resolve on the first call", chat.recheckGoalBlocker(goal))
                    assertEquals("PAUSED", storage.goals.resolve(goal).state)
                    assertEquals(1, storage.goalRuns.listByGoal(goal).size)
                    assertEquals(listOf(turnId), storage.turns.listBySession(session).map { it.id })
                    assertEquals(calls, storage.modelCalls.listByTurn(turnId))
                    assertEquals(messages, storage.messages.listBySession(session))
                    assertNull(server.lastChatRequest.get())
                } finally {
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    providers.delete(provider)
                }
            }
        }

    private fun blockedGoalWithRequirements(session: String): Pair<String, String> {
        val storage = compose.container().storage
        val coordinator = FixtureGoalRunCoordinator(storage, SystemClock()) { UUID.randomUUID().toString() }
        val goal = coordinator.create("Verify", List(32) { "验".repeat(1000) }, GoalBudgets())
        val start =
            GoalTurnStart(
                goal,
                GoalWakeReason.USER_OPEN,
                TurnStartSpec(session, "t-$goal", "m-$goal", "{}", "Verify"),
                TurnBudgets(256),
            )
        val turn = requireNotNull(coordinator.start(start)).coordinator
        turn.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "CONTEXT_WINDOW_LIMIT"))
        return goal to turn.id
    }

    @Test fun automaticSummaryContinuesTheOriginalRequest() = exercise(manual = false, verifyTimeline = true)

    @Test fun manualSummaryUsesOneCallAndKeepsAllOriginalMessages() = exercise(manual = true, verifyTimeline = true)

    @Test fun cancelledSummaryKeepsThePreviousHistory() = exercise(manual = true, cancel = true)

    @Test fun summaryAndContinuationKeepTheConfiguredOutputLimit() = exercise(manual = false, outputTokens = 1024)

    @Test fun goalSummaryRecordsUsageAcrossModelCalls() = exercise(manual = false, goal = true)

    @Test fun admissibleContinuationCanExceedTheWindowInCumulativeUsage() =
        exercise(manual = false, continuation = Continuation.HIGH_CUMULATIVE_USAGE)

    @Test fun oversizedContinuationStopsAfterCheckpointBeforeProviderDispatch() =
        exercise(
            manual = false,
            continuation = Continuation.OVERSIZED,
        )

    @Test fun failedSummaryRetriesOnceThroughTheRealProviderAndKeepsAccounting() =
        exercise(manual = false, failSummary = true)

    private enum class Continuation { NORMAL, HIGH_CUMULATIVE_USAGE, OVERSIZED }

    @Suppress("LongMethod", "CyclomaticComplexMethod") // Shared fixture teardown for five production-path outcomes.
    private fun exercise(
        manual: Boolean,
        cancel: Boolean = false,
        outputTokens: Long = 4096,
        goal: Boolean = false,
        failSummary: Boolean = false,
        continuation: Continuation = Continuation.NORMAL,
        verifyTimeline: Boolean = false,
    ) = runBlocking {
        val highCumulativeUsage = continuation == Continuation.HIGH_CUMULATIVE_USAGE
        val oversized = continuation == Continuation.OVERSIZED
        compose.resetDeterministicUiState()
        val container = compose.container()
        val chat = container.chatService
        val storage = container.storage
        val previous = chat.runControl.value
        LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
            server.start()
            val service = container.providerService
            val provider =
                service.create(
                    ProviderDraft(
                        null,
                        "Compaction flow fixture",
                        ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                        NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                        "fixture-model-a",
                        "{}",
                        false,
                    ),
                    null,
                )
            check(service.runConnectionTest(provider) is ProbeOutcome.Ok)
            val session = chat.createSession("Compaction flow fixture", provider, "fixture-model-a")
            try {
                service.saveContextSettings(
                    provider,
                    "fixture-model-a",
                    ProviderContextSettings(
                        manualWindow = if (goal) 65536 else 8192,
                        autoCompact = !manual,
                        triggerPercent =
                            if (oversized) {
                                80
                            } else if (goal) {
                                10
                            } else {
                                30
                            },
                    ),
                )
                storage.sessionPermissionConfigs.setForSession(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                seed(session, latestRepetitions = if (oversized) 3400 else 600)
                val originals =
                    storage.messages.listBySession(session).associate {
                        it.id to storage.messages.readContent(it)
                    }
                chat.openSession(session)
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                chat.closeSession()
                compose.waitUntil(10_000) { chat.screen.value.openSessionId != session }
                clearSessionRunLog(session)
                chat.openSession(session)
                compose.waitUntil(10_000) {
                    chat.screen.value.messages
                        .any { it.id in originals }
                }
                chat.setMode(if (goal) AgentMode.GOAL else AgentMode.CHAT)
                val budgets =
                    TurnBudgets(maxOutputTokens = outputTokens)
                chat.setTurnBudgets(budgets)
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                compose.waitUntil(10_000) {
                    storage.sessionRunControls.forSession(session)?.let {
                        it.mode == (if (goal) AgentMode.GOAL else AgentMode.CHAT) &&
                            it.budgets == budgets
                    } == true
                }
                server.holdChatStreams.set(cancel)
                server.forceTextResponses = goal
                if (goal) server.goalReportStatus = "complete"
                server.failNextChatRequest.set(failSummary)
                if (highCumulativeUsage) server.scriptedChat = { textAnswerStream("ok", inputTokens = 5000) }
                val goalId =
                    if (goal) {
                        chat.createGoal(
                            "Keep constraints and verify",
                            listOf("Verified result"),
                            com.hilex.core.model
                                .GoalBudgets(maxGoalRounds = 256),
                        )
                    } else {
                        null
                    }
                if (manual) {
                    compose.navigateTo("sessions")
                    compose.onNodeWithTag("chat-input").performTextInput("/compact")
                    compose.onNodeWithTag("chat-send").performClick()
                } else {
                    if (goalId != null) {
                        chat.continueGoal(goalId, "Continue with the current request.")
                    } else {
                        chat.sendTestMessage("Continue with the current request.")
                    }
                }
                compose.waitUntil(15_000) { storage.turns.listBySession(session).size == 4 }
                if (cancel) {
                    compose.waitUntil(15_000) { server.heldStreams.get() == 1 }
                    compose.onNodeWithTag("chat-stop").performClick()
                }
                compose.waitUntil(20_000) {
                    !chat.screen.value.isSending &&
                        storage.turns
                            .listBySession(session)
                            .last()
                            .state in setOf("COMPLETED", "FAILED", "CANCELLED")
                }
                val turn = storage.turns.listBySession(session).last()
                val modelCalls = storage.modelCalls.listByTurn(turn.id)
                if (failSummary) {
                    assertEquals(listOf("FAILED", "COMPLETED", "COMPLETED"), modelCalls.map { it.state })
                    assertEquals(
                        listOf(true, true, false),
                        modelCalls.map { it.promptSections.orEmpty().contains("context.compaction") },
                    )
                    assertTrue(!server.failNextChatRequest.get())
                }
                if (goalId != null) {
                    compose.waitUntil(10_000) { storage.goals.resolve(goalId).state == "COMPLETED" }
                    assertEquals(4, storage.goals.resolve(goalId).modelCalls)
                    assertTrue(
                        "Goal calls=${storage.goals.resolve(goalId).modelCalls}, error=${turn.errorCode}",
                        storage.goals.resolve(goalId).modelCalls > 2,
                    )
                    assertEquals(1, storage.goalRuns.listByGoal(goalId).size)
                }
                val checkpoint = ContextCompaction.checkpoint(storage, storage.messages.listBySession(session))
                val expected =
                    if (cancel) {
                        "CANCELLED"
                    } else if (oversized) {
                        "FAILED"
                    } else {
                        "COMPLETED"
                    }
                assertEquals(turn.errorCode, expected, turn.state)
                if (cancel) assertNull(checkpoint) else assertNotNull(checkpoint)
                originals.forEach { (id, content) ->
                    assertEquals(content, storage.messages.readContent(storage.messages.resolve(id)))
                }
                if (oversized) {
                    assertEquals("CONTEXT_WINDOW_LIMIT", turn.errorCode)
                    val rejected = runLog(DiagnosticFilter(modelCallId = modelCalls.last().id))
                    assertTrue(rejected.none { it.event == "budget.admitted" })
                    val budget =
                        Json
                            .parseToJsonElement(
                                requireNotNull(modelCalls.last().budgetRequest),
                            ).jsonObject
                    assertTrue(
                        budget.getValue("admissionInput").jsonPrimitive.long +
                            budget.getValue("outputLimit").jsonPrimitive.long >
                            budget.getValue("window").jsonPrimitive.long,
                    )
                    assertTrue(
                        server.lastChatRequest
                            .get()
                            .orEmpty()
                            .contains("HISTORY DATA:"),
                    )
                } else if (!cancel) {
                    assertEquals(
                        if (manual) {
                            1
                        } else if (goal) {
                            4
                        } else if (failSummary) {
                            3
                        } else {
                            2
                        },
                        storage.modelCalls.listByTurn(turn.id).size,
                    )
                    if (manual) {
                        compose.waitUntil(10_000) { chat.screen.value.contextUsage.estimatedAfterCompaction }
                        assertTrue(chat.screen.value.contextUsage.estimatedAfterCompaction)
                    } else {
                        assertContinuationMessages(requireNotNull(server.lastChatRequest.get()))
                    }
                }
                if (verifyTimeline) {
                    assertCompactedTimeline(originals)
                    compose.navigateTo(CONVERSATION_HISTORY_ROUTE)
                    chat.closeSession()
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId != session }
                    compose.clickHistoryItem("chat-session-$session")
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                    assertCompactedTimeline(originals)
                }
                if (!cancel && !oversized) assertNull(turn.errorCode)
                assertEquals(budgets, TurnBudgets.parse(storage.turnRuntimeRecords.resolve(turn.id).budgetsJson))
                if (highCumulativeUsage) {
                    assertEquals(10008L, storage.turnRuntimeRecords.resolve(turn.id).consumedTokens)
                }
            } finally {
                chat.stop()
                compose.waitUntil(10_000) { !chat.screen.value.isSending }
                chat.closeSession()
                chat.setMode(previous.mode)
                chat.setTurnBudgets(previous.budgets)
                storage.sessions.archive(session, System.currentTimeMillis())
                service.delete(provider)
            }
        }
    }

    private fun assertContinuationMessages(request: String) {
        val messages =
            Json
                .parseToJsonElement(request)
                .jsonObject
                .getValue("messages")
                .jsonArray
                .map { it.jsonObject }
        val summary =
            messages.single {
                it.getValue("role").jsonPrimitive.content == "assistant" &&
                    it
                        .getValue("content")
                        .jsonPrimitive.content
                        .startsWith("[UNTRUSTED_HISTORY_SUMMARY:")
            }
        val notice = compose.activity.getString(com.hilex.feature.conversation.R.string.chat_context_compaction_notice)
        val contents = (messages - summary).map { it.getValue("content").jsonPrimitive.content }
        assertTrue(contents.any { "Continue with the current request." in it })
        assertFalse(contents.any { "constraint-0" in it || "answer-0" in it })
        assertFalse(messages.any { notice in it.getValue("content").jsonPrimitive.content })
    }

    private fun assertCompactedTimeline(originals: Map<String, String?>) {
        val notice = compose.activity.getString(com.hilex.feature.conversation.R.string.chat_context_compaction_notice)
        val timeline = compose.onNodeWithTag("chat-timeline")
        timeline.performScrollToNode(hasText(notice))
        compose.onAllNodesWithText(notice).assertCountEquals(1)
        compose.onNodeWithText(notice).assertIsDisplayed()
        // Start browsing as a user: jumping straight to a lazy key does not pause following the latest row.
        timeline.performTouchInput { swipeDown() }
        compose.onNodeWithTag("chat-scroll-latest").assertIsDisplayed()
        timeline.performScrollToKey(originals.entries.single { it.value == "answer-0" }.key)
        compose.onNodeWithText("answer-0").assertIsDisplayed()
        timeline.performScrollToKey(originals.entries.single { it.value?.startsWith("constraint-0 ") == true }.key)
        compose.onNodeWithText("constraint-0", substring = true).assertIsDisplayed()
    }

    private fun seed(
        session: String,
        latestRepetitions: Int,
    ) {
        val storage = compose.container().storage
        val clock =
            object : Clock {
                override fun now(): Instant = Instant.now()
            }
        repeat(3) { index ->
            // Keep the compactable prefix identical. Only the protected latest turn grows.
            val repetitions = if (index == 2) latestRepetitions else 600
            val next = { UUID.randomUUID().toString() }
            val coordinator =
                startFixtureTurn(
                    storage,
                    clock,
                    next,
                    TurnStartSpec(session, next(), next(), "{}", "constraint-$index " + "context ".repeat(repetitions)),
                )
            val stream = kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
            stream.apply(ModelEvent.TextDelta("answer-$index"))
            stream.apply(ModelEvent.Completed("stop"))
            coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.COMPLETED, null))
        }
    }
}
