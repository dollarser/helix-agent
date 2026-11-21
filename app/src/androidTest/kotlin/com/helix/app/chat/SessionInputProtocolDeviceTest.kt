package com.helix.app.chat

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.helix.app.MainActivity
import com.helix.app.application.tools.ToolPresentationMetadata
import com.helix.app.provider.ProviderDraft
import com.helix.app.ui.container
import com.helix.app.ui.resetDeterministicUiState
import com.helix.core.model.AgentMode
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.helix.core.model.TurnState
import com.helix.core.model.input.SessionInputDelivery
import com.helix.feature.conversation.application.ChatService
import com.helix.feature.conversation.input.ChatSubmission
import com.helix.feature.conversation.input.ChatSubmissionOutcome
import com.helix.provider.api.ProbeOutcome
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Real ChatService, safe built-in tool, vendor adapters and loopback HTTP; no external-account claim. */
class SessionInputProtocolDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun chatCompletionsPreservesPresentationMetadataWithoutLeakingItIntoExecutionArgs() =
        runBlocking { exercise(ProviderProtocol.OPENAI_CHAT_COMPLETIONS) }

    @Test fun responsesPreservesToolPairingBeforeSteeringUser() =
        runBlocking {
            exercise(
                ProviderProtocol.OPENAI_RESPONSES,
            )
        }

    @Test fun anthropicPreservesToolPairingBeforeSteeringUser() =
        runBlocking { exercise(ProviderProtocol.ANTHROPIC_MESSAGES) }

    @Test fun anthropicReturnsMalformedCallErrorWithOriginalId() =
        runBlocking {
            val protocol = ProviderProtocol.ANTHROPIC_MESSAGES
            fixture(protocol) { session, wire ->
                wire.exerciseReply = { _, requestNumber ->
                    if (requestNumber == 1) {
                        SessionInputProtocolStreams.anthropicTool("time_now", "[]")
                    } else {
                        SessionInputProtocolStreams.text(protocol)
                    }
                }
                val chat = compose.container().chatService
                val turn = compose.awaitAdmittedTurn(chat.sendSubmission(submission(session, "Check the time")).await())
                compose.waitUntil(20_000) { wire.requestCount >= 2 && !chat.screen.value.isSending }
                wire.assertHealthy()
                val storage = compose.container().storage
                assertEquals(TurnState.COMPLETED.name, storage.turns.resolve(turn).state)
                assertEquals(
                    "FAILED",
                    storage.toolCalls
                        .listByTurn(turn)
                        .single()
                        .state,
                )
                val messages =
                    Json
                        .parseToJsonElement(wire.request(1))
                        .jsonObject
                        .getValue("messages")
                        .jsonArray
                val result = messages.flatMap { blocks(it.jsonObject) }.single { it.string("type") == "tool_result" }
                assertEquals(SessionInputProtocolStreams.CALL_ID, result.string("tool_use_id"))
                assertEquals("true", result.string("is_error"))
                assertTrue(result.string("content").contains("INVALID_ARGUMENTS"))
            }
        }

    private suspend fun exercise(protocol: ProviderProtocol) {
        fixture(protocol) { session, wire ->
            val chat = compose.container().chatService
            val first =
                compose.awaitAdmittedTurn(
                    chat
                        .sendSubmission(submission(session, "Read the current time"))
                        .await(),
                )
            assertTrue(wire.entered.await(10, TimeUnit.SECONDS))
            val steer =
                submission(session, SUPPLEMENT).copy(
                    delivery = SessionInputDelivery.STEER,
                    expectedTurnId = first,
                )
            assertTrue(chat.sendSubmission(steer).await().outcome is ChatSubmissionOutcome.Enqueued)
            assertEquals(1, wire.requestCount)
            wire.release.countDown()
            compose.waitUntil(20_000) { wire.requestCount >= 2 && !chat.screen.value.isSending }
            wire.assertHealthy()
            assertEquals(2, wire.requestCount)
            val storage = compose.container().storage
            assertEquals(TurnState.COMPLETED.name, storage.turns.resolve(first).state)
            assertEquals(1, storage.turns.listBySession(session).size)
            val call = storage.toolCalls.listByTurn(first).single()
            assertEquals("time_now", call.name)
            assertEquals("COMPLETED", call.state)
            assertEquals("{}", call.argsJson)
            assertEquals(SessionInputProtocolStreams.INTENT, call.modelIntent)
            assertTrue(call.callId.isNotBlank())
            assertNotNull(storage.sessionInputs.get(steer.clientRequestId)?.requestModelCallId)
            assertFalse(wire.request(0).contains(SUPPLEMENT))
            assertTrue(wire.request(0).contains(ToolPresentationMetadata.RESERVED_INTENT_KEY))
            val body = Json.parseToJsonElement(wire.request(1)).jsonObject
            when (protocol) {
                ProviderProtocol.OPENAI_CHAT_COMPLETIONS -> assertChatCompletions(body)
                ProviderProtocol.OPENAI_RESPONSES -> assertResponses(body)
                ProviderProtocol.ANTHROPIC_MESSAGES -> assertAnthropic(body)
            }
        }
    }

    private fun assertChatCompletions(body: JsonObject) {
        val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
        val assistant =
            messages.single { message ->
                message.string("role") == "assistant" && message["tool_calls"] != null
            }
        val call =
            assistant
                .getValue("tool_calls")
                .jsonArray
                .single()
                .jsonObject
        val function = call.getValue("function").jsonObject
        val result = messages.single { it.string("role") == "tool" }
        assertEquals(SessionInputProtocolStreams.CALL_ID, call.string("id"))
        assertEquals(
            com.helix.app.test
                .registeredFixtureToolName(body.toString(), "time_now"),
            function.string("name"),
        )
        assertFalse(function.string("arguments").contains(ToolPresentationMetadata.RESERVED_INTENT_KEY))
        assertEquals(call.string("id"), result.string("tool_call_id"))
    }

    private fun assertResponses(body: JsonObject) {
        val items = body.getValue("input").jsonArray.map { it.jsonObject }
        val call = items.single { it.string("type") == "function_call" }
        val result = items.single { it.string("type") == "function_call_output" }
        assertEquals(SessionInputProtocolStreams.CALL_ID, call.string("call_id"))
        assertEquals(call.string("call_id"), result.string("call_id"))
        assertEquals(
            com.helix.app.test
                .registeredFixtureToolName(body.toString(), "time_now"),
            call.string("name"),
        )
        assertFalse(call.string("arguments").contains(ToolPresentationMetadata.RESERVED_INTENT_KEY))
        assertTrue(result.string("output").isNotBlank())
        val user = items.single { it.string("role") == "user" && it.toString().contains(SUPPLEMENT) }
        assertTrue(items.indexOf(call) < items.indexOf(result))
        assertTrue(items.indexOf(result) < items.indexOf(user))
        assertEquals(1, user.getValue("content").jsonArray.count { it.jsonObject.string("text") == SUPPLEMENT })
    }

    private fun assertAnthropic(body: JsonObject) {
        val messages = body.getValue("messages").jsonArray.map { it.jsonObject }
        val assistant =
            messages.single { message ->
                message.string("role") == "assistant" && blocks(message).any { it.string("type") == "tool_use" }
            }
        val call = blocks(assistant).single { it.string("type") == "tool_use" }
        val user = messages[messages.indexOf(assistant) + 1]
        val content = blocks(user)
        val result = content.single { it.string("type") == "tool_result" }
        val supplement = content.single { it.string("type") == "text" && it.string("text") == SUPPLEMENT }
        assertEquals("user", user.string("role"))
        assertEquals(SessionInputProtocolStreams.CALL_ID, call.string("id"))
        assertEquals("time_now", call.string("name"))
        assertFalse(call.getValue("input").toString().contains(ToolPresentationMetadata.RESERVED_INTENT_KEY))
        assertEquals(call.string("id"), result.string("tool_use_id"))
        assertFalse("is_error" in result)
        assertTrue(result.getValue("content").toString().length > 2)
        assertTrue(content.indexOf(result) < content.indexOf(supplement))
        assertEquals(1, messages.flatMap(::blocks).count { it.string("type") == "tool_result" })
        assertTrue(messages.zipWithNext().all { (a, b) -> a.string("role") != b.string("role") })
    }

    private fun blocks(message: JsonObject): List<JsonObject> =
        (message["content"] as? JsonArray)?.map { it.jsonObject }.orEmpty()

    private fun JsonObject.string(key: String): String = get(key)?.jsonPrimitive?.content.orEmpty()

    private fun submission(
        session: String,
        text: String,
    ): ChatSubmission = ChatSubmission(session, 0, UUID.randomUUID().toString(), text)

    private suspend fun fixture(
        protocol: ProviderProtocol,
        block: suspend (String, SessionInputProtocolServer) -> Unit,
    ) {
        compose.resetDeterministicUiState()
        val container = compose.container()
        val chat = container.chatService
        val previous = chat.runControl.value
        SessionInputProtocolServer(protocol).use { wire ->
            wire.start()
            val provider =
                container.providerService.create(
                    ProviderDraft(
                        null,
                        "Input protocol fixture",
                        protocol,
                        NormalizedEndpoint.parse("http://127.0.0.1:${wire.port}/v1"),
                        "fixture-model-a",
                        "{}",
                        false,
                    ),
                    null,
                )
            val connection =
                container.providerService.runConnectionTest(
                    provider,
                    verifyGeneration = protocol == ProviderProtocol.ANTHROPIC_MESSAGES,
                )
            check(connection is ProbeOutcome.Ok) { "Fixture connection failed: $connection" }
            check(container.providerService.runCapabilityTest(provider) is ProbeOutcome.Ok)
            val session = chat.createSession("Input protocol fixture", provider, "fixture-model-a")
            try {
                wire.exercise = true
                chat.openSession(session)
                compose.waitUntil(10_000) { chat.screen.value.openSessionId == session }
                chat.setMode(AgentMode.ACT)
                compose.waitUntil(10_000) {
                    container.storage.sessionRunControls
                        .forSession(session)
                        ?.mode == AgentMode.ACT
                }
                com.helix.app.test
                    .discoverFixtureTool(container.toolPipeline, session, "time_now")
                block(session, wire)
            } finally {
                wire.release.countDown()
                storageStop(session)
                chat.closeSession()
                container.runControlStore.setMode(previous.mode)
                container.storage.sessions.archive(session, System.currentTimeMillis())
                container.providerService.delete(provider)
            }
        }
    }

    private suspend fun storageStop(session: String) {
        val container = compose.container()
        container.storage.turns
            .listBySession(session)
            .forEach { container.chatService.stopTurn(it.id) }
        compose.waitUntil(10_000) { !container.chatService.screen.value.isSending }
    }

    private companion object {
        const val SUPPLEMENT = "Protocol steer: retain the completed time result"
    }
}
