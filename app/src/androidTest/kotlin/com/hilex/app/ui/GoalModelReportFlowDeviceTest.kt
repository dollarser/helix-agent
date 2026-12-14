package com.hilex.app.ui

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.hilex.app.MainActivity
import com.hilex.app.eval.builtInEvaluationProvider
import com.hilex.app.eval.requireLiveEvaluation
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.core.model.GoalBudgets
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class GoalModelReportFlowDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun openEndedGoalCompletesThroughTheRealDispatcher() = fixture("complete", "COMPLETED")

    @Test fun incompleteGoalRemainsResumable() = fixture("in_progress", "PAUSED")

    @Test fun modelBlockerIsDurableAndCanBeRechecked() = fixture("blocked", "BLOCKED")

    private fun fixture(
        report: String,
        expected: String,
    ) = runBlocking {
        LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
            server.start()
            runGoalReportFlow(compose, server.port, "fixture-model-a", expected) { server.goalReportStatus = report }
        }
    }
}

class LiveGoalModelReportDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun realModelCompletesAnUnboundGoal() =
        runBlocking {
            requireLiveEvaluation()
            runGoalReportFlow(compose, null, BuiltInModel.MODEL_ID, "COMPLETED") {}
        }
}

@Suppress("LongMethod") // One end-to-end fixture includes provider/session ownership and cleanup.
private suspend fun runGoalReportFlow(
    compose: androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>,
    port: Int?,
    model: String,
    expected: String,
    afterProbe: () -> Unit,
) {
    compose.resetDeterministicUiState()
    val container = compose.container()
    val chat = container.chatService
    val storage = container.storage
    val previous = chat.runControl.value
    val provider =
        if (port == null) {
            builtInEvaluationProvider()
        } else {
            container.providerService.create(
                ProviderDraft(
                    null,
                    "Goal report fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                    model,
                    "{}",
                    false,
                ),
                null,
            )
        }
    var session: String? = null
    try {
        if (port != null) check(container.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
        afterProbe()
        session = chat.createSession("Goal report fixture", provider, model)
        container.sessionPermissionEdit.saveSessionConfig(
            session,
            com.hilex.core.policy.SessionPermissionConfig
                .of(com.hilex.core.model.SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        chat.openSession(session)
        compose.waitUntil(10000) { chat.screen.value.openSessionId == session }
        val goal =
            chat.createGoal(
                "Answer what 2 + 2 is",
                emptyList(),
                GoalBudgets(maxGoalRounds = 256),
            )
        container.agentRuntime.submit(
            com.hilex.core.agent.SubmitTurnCommand(
                session =
                    com.hilex.core.model
                        .SessionId(session),
                providerId =
                    com.hilex.core.model
                        .ProviderId(provider),
                mode = com.hilex.core.model.AgentMode.GOAL,
                text = "Answer 2 + 2. Report your Goal status, then answer briefly.",
                budgets =
                    com.hilex.core.model
                        .TurnBudgets(maxOutputTokens = 4096),
                goalId =
                    com.hilex.core.model
                        .GoalId(goal),
                clientRequestId =
                    java.util.UUID
                        .randomUUID()
                        .toString(),
                continuousGoal = false,
            ),
        )
        compose.waitUntil(180000) {
            storage.goalRuns
                .listByGoal(goal)
                .lastOrNull()
                ?.endedAt != null && !chat.screen.value.isSending
        }
        val diagnostic = storage.turns.listBySession(session).joinToString { "${it.state}:${it.errorCode}" }
        assertEquals("$diagnostic / ${storage.goals.resolve(goal).error}", expected, storage.goals.resolve(goal).state)
        val summary = chat.goalSummaries().single { it.id == goal }
        assertTrue(!summary.status.modelSummary.isNullOrBlank())
        assertEquals(expected == "PAUSED", summary.canContinue)
        if (expected == "BLOCKED") {
            assertTrue(chat.recheckGoalBlocker(goal))
            assertEquals("PAUSED", storage.goals.resolve(goal).state)
        }
        val turns = storage.turns.listBySession(session)
        assertEquals(1, turns.size)
        assertTrue(
            storage.toolCalls.listByTurn(turns.single().id).any {
                it.name == "goal_update" && it.state == "COMPLETED"
            },
        )
    } finally {
        container.taskDashboard.tasks.value
            .filter { it.sessionId == session && it.running }
            .forEach { chat.stopTask(it.id) }
        compose.waitUntil(10000) {
            container.taskDashboard.tasks.value
                .none { it.sessionId == session && it.running }
        }
        chat.closeSession()
        chat.setMode(previous.mode)
        chat.setTurnBudgets(previous.budgets)
        if (port != null) container.providerService.delete(provider)
    }
}
