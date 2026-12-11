package com.hilex.app.eval

import android.os.SystemClock
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import com.hilex.app.MainActivity
import com.hilex.app.chat.textAnswerStream
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.provider.writeSse
import com.hilex.app.ui.container
import com.hilex.app.ui.resetDeterministicUiState
import com.hilex.core.model.AgentMode
import com.hilex.core.model.NormalizedEndpoint
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.provider.api.ProbeOutcome
import com.hilex.provider.api.wire.OkHttpWireClient
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class HttpTimeoutRecoveryDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app get() = compose.container()

    private enum class Fault(
        val stage: String,
        val status: Int? = null,
    ) {
        HEADERS("CONNECT"),
        SILENCE("STREAM"),
        HEARTBEATS("STREAM"),
        REQUEST_TIMEOUT("HTTP", 408),
        GATEWAY_TIMEOUT("HTTP", 504),
    }

    @Test fun responseHeaderTimeoutStopsOriginalTurn() = exercise(Fault.HEADERS)

    @Test fun silentResponseRetriesWithinOriginalTurn() = exercise(Fault.SILENCE)

    @Test fun heartbeatSilenceRetriesWithinOriginalTurn() = exercise(Fault.HEARTBEATS)

    @Test fun requestTimeoutRetriesAfterServerDelay() = exercise(Fault.REQUEST_TIMEOUT)

    @Test fun gatewayTimeoutRetriesAfterServerDelay() = exercise(Fault.GATEWAY_TIMEOUT)

    private fun exercise(fault: Fault) =
        runBlocking {
            compose.resetDeterministicUiState()
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val model = "fixture-model-a"
                val provider =
                    app.providerService.create(
                        ProviderDraft(
                            null,
                            "HTTP timeout",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            model,
                            "{}",
                            false,
                        ),
                        null,
                    )
                try {
                    check(app.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
                    val session = app.chatService.createSession("HTTP timeout", provider, model)
                    val factory =
                        app.providerService.javaClass
                            .getDeclaredField("factory")
                            .apply { isAccessible = true }
                            .get(app.providerService)
                    val wire = factory.javaClass.getDeclaredField("wire").apply { isAccessible = true }
                    val original = wire.get(factory)
                    try {
                        wire.set(factory, OkHttpWireClient(readTimeoutMillis = READ_MS))
                        app.sessionPermissionEdit.saveSessionConfig(
                            session,
                            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                            System.currentTimeMillis(),
                        )
                        configureOwnedModelSession(app.storage, app.chatService, session, AgentMode.ACT)
                        submitAndVerify(server, session, fault)
                    } finally {
                        app.chatService.stop()
                        wire.set(factory, original)
                        app.chatService.closeSession()
                        app.storage.sessions.archive(session, System.currentTimeMillis())
                    }
                } finally {
                    app.providerService.delete(provider)
                }
            }
        }

    private suspend fun submitAndVerify(
        server: LoopbackModelServer,
        session: String,
        fault: Fault,
    ) {
        val receipts = CopyOnWriteArrayList<Long>()
        val bodies = CopyOnWriteArrayList<String>()
        val lastHeartbeat = AtomicLong()
        val disconnected = AtomicLong()
        val input = ChatSubmission(session, 0, UUID.randomUUID().toString(), "Report the fixture result for $session")
        server.scriptedChatExchange = { socket, body ->
            bodies += body
            receipts += SystemClock.elapsedRealtime()
            if (receipts.size == 1) {
                sendFault(socket, fault, lastHeartbeat)
                disconnected.set(SystemClock.elapsedRealtime())
            } else {
                writeSse(socket.getOutputStream(), textAnswerStream(ANSWER))
            }
        }
        check(
            app.chatService
                .sendSubmission(input)
                .await()
                .outcome is ChatSubmissionOutcome.Accepted,
        )
        compose.waitUntil(30_000) {
            app.storage.turns
                .listBySession(session)
                .singleOrNull()
                ?.state in
                setOf("COMPLETED", "FAILED")
        }
        val facts = verifyTurnOutcome(session, fault, receipts, bodies)
        fault.status?.let {
            assertEquals(it, facts.getInt("httpStatus"))
            assertEquals(2000, facts.getInt("retryAfterMillis"))
            assertTrue(receipts.last() - receipts.first() >= 2000)
        }
        if (fault == Fault.HEARTBEATS) {
            assertTrue(lastHeartbeat.get() - receipts.first() > READ_MS)
            assertEquals(200, facts.getInt("httpStatus"))
            // Allow timer granularity, but do not count retry backoff as socket silence.
            assertTrue(disconnected.get() - lastHeartbeat.get() >= READ_MS - 50)
        }
    }

    private fun verifyTurnOutcome(
        session: String,
        fault: Fault,
        receipts: List<Long>,
        bodies: List<String>,
    ): JSONObject {
        val turn =
            app.storage.turns
                .listBySession(session)
                .single()
        val calls = app.storage.modelCalls.listByTurn(turn.id)
        val retry = fault != Fault.HEADERS
        assertEquals(if (retry) "COMPLETED" else "FAILED", turn.state)
        assertEquals(if (retry) 2 else 1, receipts.size)
        assertEquals(receipts.size, calls.size)
        assertTrue(bodies.all { it.contains(session) })
        assertEquals("FAILED", calls.first().state)
        val facts = JSONObject(requireNotNull(calls.first().failureFacts))
        assertEquals(fault.stage, facts.getString("stage"))
        assertEquals(if (fault.status == null) "TIMEOUT" else "HTTP_STATUS", facts.getString("reason"))
        assertEquals(retry, facts.getBoolean("retryable"))
        assertFalse(facts.getBoolean("receiving"))
        assertTrue(
            app.storage.toolCalls
                .listByTurn(turn.id)
                .isEmpty(),
        )
        assertEquals("TIMEOUT", facts.getString("code"))
        assertFalse(facts.getBoolean("hasText"))
        assertEquals(if (retry) "RETRY_PLANNED" else "NOT_RETRYABLE", facts.getString("recoveryDecision"))
        if (retry) {
            assertEquals("COMPLETED", calls.last().state)
            val reply =
                app.storage.messages
                    .byTurn(turn.id)
                    .single { it.role == "ASSISTANT" }
            assertEquals(ANSWER, app.storage.messages.readContent(reply))
        } else {
            assertEquals("TIMEOUT", turn.errorCode)
        }
        return facts
    }

    private fun sendFault(
        socket: Socket,
        fault: Fault,
        lastHeartbeat: AtomicLong,
    ) {
        val out = socket.getOutputStream()
        if (fault.status != null) {
            out.write(
                "HTTP/1.1 ${fault.status} Timeout\r\nRetry-After: 2\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    .toByteArray(),
            )
            out.flush()
            return
        }
        if (fault != Fault.HEADERS) {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
        }
        if (fault == Fault.HEARTBEATS) {
            repeat(12) {
                Thread.sleep(100)
                out.write(": heartbeat\n\n".toByteArray())
                out.flush()
            }
            lastHeartbeat.set(SystemClock.elapsedRealtime())
        }
        // Keep the exchange open until the client's read deadline closes the connection.
        socket.soTimeout = 10_000
        socket.getInputStream().read()
    }

    private companion object {
        const val READ_MS = 750L
        const val ANSWER = "HTTP_FIXTURE_SETTLED"
    }
}
