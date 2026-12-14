package com.hilex.app

import android.app.Application
import android.content.Context
import android.os.Process
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.chat.toolCallStream
import com.hilex.app.infrastructure.agent.RoomTurnRoundStore
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.ui.ASYNC_UI_TIMEOUT_MILLIS
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.SystemClock
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.HelixStorage
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/**
 * HXA-204 slice 4 — the cross-execution-domain recovery journey on a real device.
 *
 * Five persisted failure facts (network, expired auth, revoked permission, an interrupted turn
 * with a parked side effect, and a user cancel) are seeded through the production coordinator,
 * then the app process is killed (two-phase `recoveryPhase` protocol, D8). On restart the test
 * proves the facts survive under a new PID with zero re-execution, and that each real recovery
 * entry point does exactly what its class promises: reconnect/grant only repair (no re-submit),
 * query only reconciles a parked call (never replays), a cancel renders no auto-continue, and a
 * retry after a live network failure produces exactly one new call that supersedes the failure.
 *
 * The seeded turns carry no provider and no user message, so the retry *admission* (a turn-state
 * fact) renders `chat-retry` but executing it is a no-op here — the live journey below exercises
 * the real new-call path with a loopback provider instead.
 */
@RunWith(AndroidJUnit4::class)
@Suppress("TooManyFunctions")
class RecoveryJourneyDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun seedStandaloneFixture() {
        if (recoveryPhase() == null) seedRecoveryHistory(containerFromApp())
    }

    // ---- two-phase process-death recovery (D8 protocol): facts persist, nothing re-executes ----

    @Test
    fun recoveryFactsSurviveProcessDeathWithoutReexecution() {
        val container = containerFromApp()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val phase = recoveryPhase()
        if (phase == "verify") {
            val markerPid = readRecoveryMarker(context)
            assertNotEquals("the app process must restart under a new pid", markerPid, Process.myPid())
            assertSeededRecovery(container)
            return
        }
        seedRecoveryHistory(container)
        if (phase == "setup") {
            writeRecoveryMarker(context)
            Process.killProcess(Process.myPid())
            error("the process must die once the marker is published")
        }
        assertSeededRecovery(container)
    }

    // ---- recovery-button journeys: each operation does exactly its class, never a replay ----

    @Test fun repairFactsCanBeReadWithoutNavigationAndAreRejectedAfterSessionChange() =
        runBlocking {
            val chat = compose.container().chatService
            val turn = openAndAwaitPanel(SESSION_NET)
            val target = requireNotNull(chat.recoveryReconnect(turn).await())
            assertEquals(SESSION_NET, target.sessionId)
            assertEquals(turn, target.turnId)
            assertEquals(SESSION_NET, chat.screen.value.openSessionId)
            compose.onNodeWithTag("recovery-reconnect-$turn").assertIsDisplayed()
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertEquals(SESSION_NET, chat.screen.value.openSessionId)
            compose.onNodeWithTag("recovery-reconnect-$turn").assertIsDisplayed()
            openAndAwaitPanel(SESSION_CAP)
            org.junit.Assert.assertFalse(target.matches(chat.screen.value.openSessionId, turn))
            org.junit.Assert.assertNull(chat.recoveryReconnect(turn).await())
        }

    @Test
    fun networkFailureOffersReconnectAndNeverAutoReplays() {
        assumeTrue(recoveryPhase() != "setup")
        val container = compose.container()
        val turnId = openAndAwaitPanel(SESSION_NET)
        val turnCount =
            container.storage.turns
                .listBySession(SESSION_NET)
                .size
        compose.onNodeWithTag("recovery-reconnect-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertIsDisplayed()
        compose.onNodeWithTag("recovery-reconnect-$turnId").performClick()
        awaitProvidersScreen()
        assertEquals(
            "reconnect repairs the connection and must not re-execute the turn",
            turnCount,
            container.storage.turns
                .listBySession(SESSION_NET)
                .size,
        )
    }

    @Test
    fun expiredAuthFixtureKeepsReconnectAndRetryAdmission() {
        assumeTrue(recoveryPhase() != "setup")
        val turnId = openAndAwaitPanel(SESSION_AUTH)
        // No recovery-reason line for AUTH (only RESULT_UNKNOWN and CANCELLED add one); the turn's
        // error area already shows the code. Assert the two admitted operations.
        compose.onNodeWithTag("recovery-reconnect-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertIsDisplayed()
    }

    @Test
    fun revokedPermissionOffersGrantAndNeverAutoReplays() {
        assumeTrue(recoveryPhase() != "setup")
        val container = compose.container()
        val turnId = openAndAwaitPanel(SESSION_CAP)
        val turnCount =
            container.storage.turns
                .listBySession(SESSION_CAP)
                .size
        compose.onNodeWithTag("recovery-grant-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertIsDisplayed()
        compose.onNodeWithTag("recovery-grant-$turnId").performClick()
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("screen-permissions").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            "granting permission must not re-execute the turn",
            turnCount,
            container.storage.turns
                .listBySession(SESSION_CAP)
                .size,
        )
    }

    @Test
    fun unknownResultIsQueryOnlyAndARepeatQueryStaysNoop() {
        assumeTrue(recoveryPhase() != "setup")
        val container = compose.container()
        val storage = container.storage
        val turnId = openAndAwaitPanel(SESSION_INT)
        compose.onNodeWithTag("recovery-reason-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("recovery-query-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertDoesNotExist()
        val parkedBefore = storage.toolCalls.listByTurn(turnId).single()
        compose.onNodeWithTag("recovery-query-$turnId").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("recovery-query-$turnId").performClick()
        compose.waitForIdle()
        assertEquals("a repeated query must not re-execute the turn", 1, storage.turns.listBySession(SESSION_INT).size)
        assertEquals(
            "the parked side effect is only reconciled, never replayed",
            parkedBefore.state,
            storage.toolCalls
                .listByTurn(turnId)
                .single()
                .state,
        )
    }

    @Test
    fun cancelledTurnRendersNoAutoContinueOperation() {
        assumeTrue(recoveryPhase() != "setup")
        val turnId = openAndAwaitPanel(SESSION_CANCEL)
        compose.onNodeWithTag("recovery-reason-$turnId").assertIsDisplayed()
        compose.onNodeWithTag("chat-retry").assertDoesNotExist()
        compose.onNodeWithTag("recovery-continue-$turnId").assertDoesNotExist()
        compose.onNodeWithTag("recovery-reconnect-$turnId").assertDoesNotExist()
    }

    // ---- the live new-call path: a retry after a real network failure is one fresh call, not a replay ----

    @Test
    fun retryAfterNetworkFailureIsExactlyOneNewCallNotAReplay() {
        assumeTrue(recoveryPhase() != "setup")
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val previous = chat.runControl.value
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(container, server.port)
                val session = chat.createSession("HXA204 recovery retry fixture", provider, MODEL)
                try {
                    chat.openTestSessionControl(session, AgentMode.CHAT, TurnBudgets(maxOutputTokens = 128))
                    settle {
                        container.storage.sessionRunControls.forSession(session)?.let {
                            it.mode == AgentMode.CHAT && it.budgets == TurnBudgets(maxOutputTokens = 128)
                        } == true && chat.screen.value.openSessionId == session
                    }
                    server.holdChatStreams.set(true)
                    chat.sendTestMessage(session, "Recover me, please.")
                    settle { server.heldStreams.get() == 1 }
                    // A peer close mid-stream is the production 断网 outcome: a FAILED transport turn.
                    requireNotNull(server.heldSocket.get()).close()
                    settle {
                        chat.screen.value.activeTurn
                            ?.state
                            ?.name == "FAILED"
                    }
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) { compose.onNodeWithTag("chat-retry").isDisplayed() }
                    assertEquals(
                        "only the failed turn exists before the retry",
                        1,
                        storage.turns.listBySession(session).size,
                    )
                    server.holdChatStreams.set(false)
                    compose.onNodeWithTag("chat-retry").performClick()
                    settle {
                        storage.turns.listBySession(session).size == 2 &&
                            chat.screen.value.activeTurn
                                ?.state
                                ?.name == "COMPLETED"
                    }
                    assertEquals(listOf("FAILED", "COMPLETED"), storage.turns.listBySession(session).map { it.state })
                    compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
                        compose.onAllNodesWithTag("chat-retry").fetchSemanticsNodes().isEmpty()
                    }
                } finally {
                    chat.stop()
                    settle { !chat.screen.value.isSending }
                    chat.closeSession()
                    chat.setMode(previous.mode)
                    chat.setTurnBudgets(previous.budgets)
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(provider)
                }
            }
        }
    }

    @Test fun freshMessageCompletesWhileOriginalEffectRemainsUnknown() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.forceTextResponses = true
                server.start()
                val provider = createProvider(container, server.port)
                val session = chat.createSession("Recovery follow-up", provider, MODEL)
                try {
                    val original = UUID.randomUUID().toString()
                    seedTerminalTurn(storage, SystemClock(), session, original, null, TurnState.INTERRUPTED, 0L)
                    storage.toolCalls.append(
                        "$original-action",
                        original,
                        "gesture",
                        "mobile_click",
                        "1",
                        "{}",
                        "INTERRUPTED",
                    )
                    val call = storage.toolCalls.listByTurn(original).single()
                    chat.openSession(session)
                    settle { chat.screen.value.openSessionId == session }
                    chat.sendTestMessage(session, "What is two plus two?")
                    settle { storage.turns.listBySession(session).any { it.id != original && it.state == "COMPLETED" } }
                    val successor = storage.turns.listBySession(session).single { it.id != original }
                    assertTrue(storage.modelCalls.listByTurn(successor.id).isNotEmpty())
                    assertTrue(storage.toolCalls.listByTurn(successor.id).isEmpty())
                    assertEquals("INTERRUPTED", storage.turns.resolve(original).state)
                    assertEquals(call, storage.toolCalls.listByTurn(original).single())
                    org.junit.Assert.assertNull(storage.toolResults.byToolCall(call.id))
                } finally {
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(provider)
                }
            }
        }

    @Test fun retryOfFailedSuccessorKeepsChangedObjectiveThroughToolBackfill() =
        runBlocking {
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            val objective = "Find a tool for telling the time."
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val provider = createProvider(container, server.port)
                val session = chat.createSession("Changed objective after interruption", provider, MODEL)
                try {
                    val original = seedInterruptedClick(storage, session)
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    chat.openTestSessionControl(session, AgentMode.ACT, TurnBudgets(maxOutputTokens = 512))
                    server.holdChatStreams.set(true)
                    chat.sendTestMessage(session, objective)
                    settle { server.heldStreams.get() == 1 }
                    val fresh = requireNotNull(server.lastChatRequest.get())
                    server.holdChatStreams.set(false)
                    requireNotNull(server.heldSocket.get()).close()
                    val successor = storage.turns.listBySession(session).single { it.id != original }
                    settle { chat.screen.value.retryTargetTurnId == successor.id && !chat.screen.value.isSending }
                    assertEquals("FAILED", storage.turns.resolve(successor.id).state)
                    assertEquals(original, successor.recoveryFromTurnId)

                    val retryRequests = CopyOnWriteArrayList<String>()
                    server.scriptedChat = { body ->
                        retryRequests.add(body)
                        if (retryRequests.size == 1) {
                            toolCallStream("new-search", JSONObject.quote("tools_search"), """{"query":"time_now"}""")
                        } else {
                            textAnswerStream("Fixture stream ended.")
                        }
                    }
                    chat.retry()
                    settle {
                        storage.turns
                            .listBySession(session)
                            .last()
                            .state == "COMPLETED"
                    }
                    assertEquals(2, retryRequests.size)
                    assertChangedObjective(fresh, objective)
                    assertChangedObjective(retryRequests.first(), objective)
                    assertChangedObjective(retryRequests.last(), objective, backfill = true)
                    assertEquals(
                        listOf("INTERRUPTED", "FAILED", "COMPLETED"),
                        storage.turns.listBySession(session).map { it.state },
                    )
                    assertClickStillInterrupted(storage, original)
                } finally {
                    chat.closeSession()
                    storage.sessions.archive(session, System.currentTimeMillis())
                    container.providerService.delete(provider)
                }
            }
        }

    private fun assertClickStillInterrupted(
        storage: HelixStorage,
        original: String,
    ) {
        val click = storage.toolCalls.listByTurn(original).single { it.callId == "old-click" }
        assertEquals("INTERRUPTED", click.state)
        org.junit.Assert.assertNull(storage.toolResults.byToolCall(click.id))
    }

    private fun seedInterruptedClick(
        storage: HelixStorage,
        session: String,
    ): String {
        val turn = UUID.randomUUID().toString()
        seedTerminalTurn(storage, SystemClock(), session, turn, null, TurnState.INTERRUPTED, 0L)

        fun message(
            role: String,
            kind: String,
            text: String,
        ) = storage.messages.append(UUID.randomUUID().toString(), session, turn, role, kind, text)
        message("USER", "TEXT", "Click the button on the old screen.")
        message("ASSISTANT", "TEXT", "I will click the stale button.")
        val progress = "Old task pending: press the confirmation button."
        val waitArgs = """{"condition":"present","selector":{"text":"Confirm"},"timeoutMs":500}"""
        message(
            "ASSISTANT",
            "TOOL_CALLS",
            """[{"id":"old-wait","name":"mobile_wait","arguments":${JSONObject.quote(waitArgs)}}]""",
        )
        message(
            "TOOL",
            "TOOL_RESULT",
            """{"id":"old-wait","tool":"mobile_wait","status":"FAILED","summary":"Timed out. $progress"}""",
        )
        storage.toolCalls.append("$turn-wait", turn, "old-wait", "mobile_wait", "1", waitArgs, "FAILED")
        storage.toolResults.append("$turn-timeout", "$turn-wait", "FAILED", "Timed out. $progress", null)
        message(
            "ASSISTANT",
            "TOOL_CALLS",
            """[{"id":"old-click","name":"mobile_click","arguments":"{\"target\":{\"ref\":\"old-button\"}}"}]""",
        )
        storage.toolCalls.append(
            "$turn-click",
            turn,
            "old-click",
            "mobile_click",
            "1",
            """{"target":{"ref":"old-button"}}""",
            "INTERRUPTED",
        )
        return turn
    }

    private fun assertChangedObjective(
        body: String,
        objective: String,
        backfill: Boolean = false,
    ) {
        val array = JSONObject(body).getJSONArray("messages")
        val messages = (0 until array.length()).map(array::getJSONObject)
        val users = messages.filter { it.getString("role") == "user" }
        assertTrue(users.first().getString("content").contains("Click the button on the old screen."))
        assertTrue(users.last().getString("content").contains(objective))
        val calls =
            messages.mapNotNull { it.optJSONArray("tool_calls") }.flatMap { batch ->
                (0 until batch.length()).map { batch.getJSONObject(it).getString("id") }
            }
        val expected = if (backfill) listOf("new-search") else emptyList()
        assertEquals(expected, calls)
        val results = messages.filter { it.getString("role") == "tool" }
        assertEquals(expected, results.map { it.getString("tool_call_id") })
        assertTrue(results.none { "Old task pending" in it.getString("content") })
        if (backfill) assertTrue(results.single().getString("content").contains("[SUCCEEDED]"))
        assertEquals(if (backfill) "tool" else "user", messages.last().getString("role"))
        assertTrue(messages.none { it.optString("content").contains("I will click the stale button.") })
    }

    // ---- helpers ----

    private fun openAndAwaitPanel(sessionId: String): String {
        val container = compose.container()
        val turnId =
            container.storage.turns
                .listBySession(sessionId)
                .single()
                .id
        compose.resetDeterministicUiState()
        container.chatService.openSession(sessionId)
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("recovery-panel-$turnId").fetchSemanticsNodes().isNotEmpty()
        }
        return turnId
    }

    private fun awaitProvidersScreen() {
        compose.waitUntil(ASYNC_UI_TIMEOUT_MILLIS) {
            compose.onAllNodesWithTag("provider-group-USER_CONFIGURED").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun seedRecoveryHistory(container: AppContainer) {
        val storage = container.storage
        val clock = SystemClock()
        val now = clock.now().toEpochMilli()
        seedSession(storage, SESSION_NET, "HXA204 recovery network")
        seedTerminalTurn(storage, clock, SESSION_NET, TURN_NET, "TRANSPORT", TurnState.FAILED, now)
        seedSession(storage, SESSION_AUTH, "HXA204 recovery expired auth")
        seedTerminalTurn(storage, clock, SESSION_AUTH, TURN_AUTH, "AUTH", TurnState.FAILED, now)
        seedSession(storage, SESSION_CAP, "HXA204 recovery revoked permission")
        seedTerminalTurn(storage, clock, SESSION_CAP, TURN_CAP, "PERMISSION", TurnState.FAILED, now)
        seedSession(storage, SESSION_INT, "HXA204 recovery unknown result")
        seedTerminalTurn(storage, clock, SESSION_INT, TURN_INT, null, TurnState.INTERRUPTED, now)
        if (storage.toolCalls.listByTurn(TURN_INT).isEmpty()) {
            storage.toolCalls.append("$TURN_INT-bash", TURN_INT, "call-bash", "bash", "1", "{}", "NEEDS_REVIEW")
        }
        seedSession(storage, SESSION_CANCEL, "HXA204 recovery cancelled")
        seedTerminalTurn(storage, clock, SESSION_CANCEL, TURN_CANCEL, null, TurnState.CANCELLED, now)
    }

    private fun seedSession(
        storage: HelixStorage,
        sessionId: String,
        title: String,
    ) {
        if (storage.sessions.list().none { it.id == sessionId }) {
            storage.sessions.create(sessionId, title, null, null, SystemClock().now().toEpochMilli())
        }
    }

    private fun seedTerminalTurn(
        storage: HelixStorage,
        clock: SystemClock,
        sessionId: String,
        turnId: String,
        errorCode: String?,
        target: TurnState,
        createdAt: Long,
    ) {
        if (storage.turns.find(turnId) != null) return
        RoomTurnRoundStore.start(
            storage,
            clock,
            { UUID.randomUUID().toString() },
            TurnStartSpec(sessionId, turnId, "$turnId-model", "recovery-fixture", null),
        )
        val started = storage.turns.resolve(turnId)
        // endedAt == startedAt satisfies the repository's endedAt >= startedAt invariant.
        val endedAt = started.startedAt.coerceAtLeast(createdAt)
        var turn = started
        when (target) {
            TurnState.FAILED -> {
                turn = storage.turns.updateState(turn, TurnState.FAILED, turn.stepCount, endedAt, errorCode)
            }

            TurnState.INTERRUPTED -> {
                turn = storage.turns.updateState(turn, TurnState.INTERRUPTED, turn.stepCount, null, null)
            }

            TurnState.CANCELLED -> {
                turn = storage.turns.updateState(turn, TurnState.CANCELLING, turn.stepCount, null, null)
                turn = storage.turns.updateState(turn, TurnState.CANCELLED, turn.stepCount, endedAt, null)
            }

            else -> {
                error("unsupported recovery fixture state $target")
            }
        }
    }

    private fun assertSeededRecovery(container: AppContainer) {
        val storage = container.storage
        for (sessionId in listOf(SESSION_NET, SESSION_AUTH, SESSION_CAP, SESSION_INT, SESSION_CANCEL)) {
            assertEquals(
                "the fixture session keeps exactly its one seeded turn",
                1,
                storage.turns.listBySession(sessionId).size,
            )
        }
        assertEquals("FAILED", storage.turns.resolve(TURN_NET).state)
        assertEquals("TRANSPORT", storage.turns.resolve(TURN_NET).errorCode)
        assertEquals("FAILED", storage.turns.resolve(TURN_AUTH).state)
        assertEquals("AUTH", storage.turns.resolve(TURN_AUTH).errorCode)
        assertEquals("FAILED", storage.turns.resolve(TURN_CAP).state)
        assertEquals("PERMISSION", storage.turns.resolve(TURN_CAP).errorCode)
        assertEquals("INTERRUPTED", storage.turns.resolve(TURN_INT).state)
        assertEquals("CANCELLED", storage.turns.resolve(TURN_CANCEL).state)
        val parked = storage.toolCalls.listByTurn(TURN_INT).single()
        assertEquals("NEEDS_REVIEW", parked.state)
        assertEquals("call-bash", parked.callId)
    }

    private fun containerFromApp(): AppContainer =
        (ApplicationProvider.getApplicationContext<Application>() as HelixApplication).appContainer

    private fun recoveryPhase(): String? = InstrumentationRegistry.getArguments().getString(RECOVERY_PHASE_KEY)

    private fun writeRecoveryMarker(context: Context) {
        context.noBackupFilesDir.resolve(PID_MARKER).writeText(Process.myPid().toString())
    }

    private fun readRecoveryMarker(context: Context): Int {
        val pid =
            context.noBackupFilesDir
                .resolve(PID_MARKER)
                .readText()
                .trim()
                .toInt()
        assertTrue("the recovery marker must hold a numeric pid", pid > 0)
        return pid
    }

    private suspend fun createProvider(
        container: AppContainer,
        port: Int,
    ): String {
        val service = container.providerService
        val id =
            service.create(
                ProviderDraft(
                    null,
                    "HXA204 recovery retry provider",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                    MODEL,
                    "{}",
                    false,
                ),
                null,
            )
        check(service.runConnectionTest(id) is ProbeOutcome.Ok)
        return id
    }

    private fun settle(condition: () -> Boolean) {
        val deadline = System.nanoTime() + SETTLE_TIMEOUT_NANOS
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(25)
        assertTrue("the production state must settle", condition())
    }

    private companion object {
        const val RECOVERY_PHASE_KEY = "recoveryPhase"
        const val PID_MARKER = "recovery-device-pid"
        const val SETTLE_TIMEOUT_NANOS = 30_000_000_000L
        const val MODEL = "fixture-model-a"
        const val SESSION_NET = "recovery-net-session"
        const val TURN_NET = "recovery-net-turn"
        const val SESSION_AUTH = "recovery-auth-session"
        const val TURN_AUTH = "recovery-auth-turn"
        const val SESSION_CAP = "recovery-cap-session"
        const val TURN_CAP = "recovery-cap-turn"
        const val SESSION_INT = "recovery-int-session"
        const val TURN_INT = "recovery-int-turn"
        const val SESSION_CANCEL = "recovery-cancel-session"
        const val TURN_CANCEL = "recovery-cancel-turn"
    }
}
