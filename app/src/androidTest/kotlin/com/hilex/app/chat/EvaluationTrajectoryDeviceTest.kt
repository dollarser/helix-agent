package com.hilex.app.chat

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.hilex.app.MainActivity
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.provider.api.ProbeOutcome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Scripted provider verifies Harness backfill/recovery, not model reasoning quality. */
class EvaluationTrajectoryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun failedReadBackfillsErrorThenChangesToolWithoutRepeatingTheFailure() {
        val missing = "eval-missing-${UUID.randomUUID()}.txt"
        runTrajectory(
            "Read the fixture; if unavailable, report the current time instead.",
            { index, body, session -> response(index, body, session, missing) },
            ::assertTrajectory,
        )
    }

    @Test
    fun malformedAndNonObjectArgumentsBackfillWithoutDispatchingReplacement() {
        val inputs = listOf("{\"bad\":", "[42]")
        runTrajectory("Exercise the time fixture.", { index, body, _ ->
            if (index > 1) assertRejectedBackfill(body, "bad-${index - 1}")
            when (index) {
                1, 2 -> toolCallStream("bad-$index", "\"time_now\"", inputs[index - 1])
                3 -> textAnswerStream("Rejected calls received.")
                else -> error("Unexpected request after final answer")
            }
        }) { session, requests ->
            val storage = compose.container().storage
            val turn = storage.turns.listBySession(session).single()
            assertEquals("COMPLETED", turn.state)
            assertEquals(3, requests)
            val calls = storage.toolCalls.listByTurn(turn.id)
            assertEquals(inputs, calls.map { it.argsJson })
            calls.forEach { call ->
                assertEquals("FAILED", storage.toolResults.byToolCall(call.id)?.status)
                val event = storage.auditEvents.listByCorrelation(call.id).single { it.type == "tool_dispatch" }
                val audit = Json.parseToJsonElement(event.redactedPayload).jsonObject
                assertEquals("INVALID_ARGUMENTS", audit.getValue("code").jsonPrimitive.content)
                assertEquals("FRAMEWORK", audit.getValue("decisionSource").jsonPrimitive.content)
                assertEquals(kotlinx.serialization.json.JsonNull, audit.getValue("operationClass"))
                assertEquals(kotlinx.serialization.json.JsonNull, audit.getValue("executionStartedAt"))
            }
        }
    }

    private fun assertRejectedBackfill(
        body: String,
        id: String,
    ) {
        val messages =
            Json
                .parseToJsonElement(body)
                .jsonObject
                .getValue("messages")
                .jsonArray
                .map { it.jsonObject }
        val call =
            messages
                .flatMap { it["tool_calls"]?.jsonArray.orEmpty() }
                .map { it.jsonObject }
                .single { it.getValue("id").jsonPrimitive.content == id }
        val function = call.getValue("function").jsonObject
        assertEquals("time_now", function.getValue("name").jsonPrimitive.content)
        assertEquals(
            """{"__helix_rejected_arguments":"INVALID_JSON_OBJECT"}""",
            function.getValue("arguments").jsonPrimitive.content,
        )
        val result = messages.single { it["tool_call_id"]?.jsonPrimitive?.content == id }
        assertTrue(
            result
                .getValue("content")
                .jsonPrimitive.content
                .startsWith("[INVALID_ARGUMENTS]"),
        )
    }

    private fun runTrajectory(
        prompt: String,
        script: (Int, String, String) -> String,
        verify: (String, Int) -> Unit,
    ) = runBlocking {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val chat = container.chatService
        LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
            server.start()
            val provider = createProvider(server.port)
            check(container.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
            val session = chat.createSession("Tool recovery eval", provider, "fixture-model-a")
            val requests = AtomicInteger()
            val fixtureFailure = AtomicReference<Throwable?>()
            try {
                server.scriptedChat = { body ->
                    try {
                        script(requests.incrementAndGet(), body, session)
                    } catch (failure: Throwable) {
                        fixtureFailure.set(failure)
                        throw failure
                    }
                }
                chat.openSession(session)
                chat.setMode(AgentMode.ACT)
                compose.waitUntil(20_000) {
                    container.storage.sessionRunControls
                        .forSession(session)
                        ?.mode == AgentMode.ACT
                }
                com.hilex.app.test
                    .discoverFixtureTool(container.toolPipeline, session, "time_now")
                val submission =
                    ChatSubmission(
                        session,
                        0,
                        UUID.randomUUID().toString(),
                        prompt,
                        emptyList(),
                    )
                compose.awaitAdmittedTurn(chat.sendSubmission(submission).await())
                awaitRecovery(session, requests, fixtureFailure)
                verify(session, requests.get())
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

    private fun assertTrajectory(
        session: String,
        requests: Int,
    ) {
        val storage = compose.container().storage
        val turn = storage.turns.listBySession(session).single()
        val calls = storage.toolCalls.listByTurn(turn.id)
        assertEquals("COMPLETED", turn.state)
        assertEquals(listOf("read", "time_now"), calls.map { it.name })
        assertEquals(listOf("FAILED", "COMPLETED"), calls.map { it.state })
        assertEquals(3, storage.modelCalls.listByTurn(turn.id).size)
        assertEquals(3, requests)
    }

    private fun awaitRecovery(
        session: String,
        requests: AtomicInteger,
        fixtureFailure: AtomicReference<Throwable?>,
    ) {
        val container = compose.container()
        val chat = container.chatService
        try {
            compose.waitUntil(20_000) {
                fixtureFailure.get() != null || (requests.get() >= 3 && !chat.screen.value.isSending)
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(
                "requests=${requests.get()}, turns=${container.storage.turns.listBySession(
                    session,
                )}, screen=${chat.screen.value}",
                failure,
            )
        }
        fixtureFailure.get()?.let { throw AssertionError("Scripted provider verifier failed", it) }
    }

    private suspend fun createProvider(port: Int): String =
        compose.container().providerService.create(
            ProviderDraft(
                null,
                "Trajectory fixture",
                ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                "fixture-model-a",
                "{}",
                false,
            ),
            null,
        )

    private fun response(
        index: Int,
        body: String,
        session: String,
        missing: String,
    ): String =
        when (index) {
            1 -> {
                toolCallStream("eval-read", "\"read\"", """{"path":"$missing"}""")
            }

            2 -> {
                val messages =
                    Json
                        .parseToJsonElement(body)
                        .jsonObject
                        .getValue("messages")
                        .jsonArray
                val backfill =
                    messages.map { it.jsonObject }.single {
                        it["role"]?.jsonPrimitive?.content == "tool" &&
                            it["tool_call_id"]?.jsonPrimitive?.content == "eval-read"
                    }
                val outcome = backfill.getValue("content").jsonPrimitive.content
                check(outcome.startsWith("[TOOL_FAILED]"))
                check(outcome.contains(missing))
                val storage = compose.container().storage
                val turn = storage.turns.listBySession(session).single()
                val call = storage.toolCalls.listByTurn(turn.id).single()
                check(call.state == "FAILED")
                val result = requireNotNull(storage.toolResults.byToolCall(call.id))
                check(result.status == "FAILED")
                toolCallStream("eval-time", "\"time_now\"", "{}")
            }

            3 -> {
                // Hold the first reply byte until the UI has observed the committed third model round.
                val container = compose.container()
                val turn =
                    container.storage.turns
                        .listBySession(session)
                        .single()
                check(
                    container.storage.toolCalls
                        .listByTurn(turn.id)
                        .last()
                        .state == "COMPLETED",
                )
                runBlocking {
                    withTimeout(5_000) {
                        container.chatService.screen.first { screen ->
                            screen.activeTurn?.let {
                                it.id == turn.id && it.modelStep == turn.stepCount &&
                                    it.state in setOf(TurnState.WAITING_MODEL, TurnState.RECEIVING_MODEL)
                            } == true
                        }
                    }
                }
                textAnswerStream("Recovered using a different read-only tool.")
            }

            else -> {
                error("Unexpected retry in fixed trajectory")
            }
        }
}
