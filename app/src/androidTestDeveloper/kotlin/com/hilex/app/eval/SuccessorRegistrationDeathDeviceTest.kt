package com.hilex.app.eval

import android.os.Process
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.audit.runLog
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.provider.ProviderDraft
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** The host input-server.py fixture stays reachable through adb reverse across both instrumentations. */
class SuccessorRegistrationDeathDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val c get() = compose.container()
    private val storage get() = c.storage
    private val chat get() = c.chatService
    private val marker get() = File(compose.activity.noBackupFilesDir, "successor-registration.json")

    private val pidMarker get() = File(marker.parentFile, "recovery-device-pid")

    @Test fun registeredSuccessorIsInterruptedBeforeTransport() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            val phase = args.getString("recoveryPhase")
            assumeTrue("Requires two instrumentation processes and a host peer", phase != null)
            val port = args.getString("fixturePort", "18483").toInt()
            require(port in 1..65535)
            val peer = "http://127.0.0.1:$port"
            withTimeout(30_000) { (compose.activity.application as HelixApplication).runtimeRecoveryReady.await() }
            when (phase) {
                "setup" -> setup(peer)
                "verify" -> verify(peer)
                else -> error("Unknown recovery phase $phase")
            }
        }

    private suspend fun createProbedProvider(
        peer: String,
        model: String,
    ): String {
        val provider =
            c.providerService.create(
                ProviderDraft(
                    null,
                    "Successor death fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("$peer/v1"),
                    model,
                    "{}",
                    false,
                ),
                null,
            )
        check(c.providerService.runConnectionTest(provider) is ProbeOutcome.Ok)
        return provider
    }

    private suspend fun setup(peer: String) {
        compose.resetDeterministicUiState()
        val model = "fixture-model-a"
        val provider = createProbedProvider(peer, model)
        val session = chat.createSession("Successor registration recovery", provider, model)
        c.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        configureOwnedModelSession(storage, chat, session, AgentMode.ACT)
        control(peer, "/__control/reset", "POST")
        control(peer, "/__control/mode", "POST", """{"mode":"successor-registration"}""")
        assertEquals(0, requests(peer))
        submit(session)
        compose.waitUntil(30_000) {
            val turn = storage.turns.listBySession(session).singleOrNull()
            turn?.state == "WAITING_MODEL" && storage.modelCalls.listByTurn(turn.id).size == 3
        }
        val turn = storage.turns.listBySession(session).single()
        val calls = storage.modelCalls.listByTurn(turn.id)
        assertEquals(listOf("COMPLETED", "FAILED", "RUNNING"), calls.map { it.state })
        val prior = calls[1]
        val next = calls[2]
        val filter = DiagnosticFilter(turnId = turn.id, source = "model")
        compose.waitUntil(10_000) { runLog(filter).any { it.event == "model.retry_scheduled" } }
        val handoff = runLog(filter).single { it.event == "model.retry_scheduled" }
        assertEquals(prior.id, handoff.modelCallId)
        assertEquals(next.id, JSONObject(handoff.body).getString("nextModelCallId"))
        val tool = storage.toolCalls.listByTurn(turn.id).single()
        assertEquals("tools_search", tool.name)
        assertEquals("COMPLETED", tool.state)
        val result = requireNotNull(storage.toolResults.byToolCall(tool.id))
        val count = requests(peer)
        assertEquals(2, count)
        val originalFailure = checkedFailureFacts(turn.id, prior.id)
        val facts =
            JSONObject()
                .put("pid", Process.myPid())
                .put("session", session)
                .put("turn", turn.id)
                .put("provider", provider)
                .put("peer", peer)
                .put("requests", count)
                .put("first", calls.first().id)
                .put(
                    "failureFacts",
                    originalFailure,
                ).put("failed", prior.id)
                .put("next", next.id)
                .put("tool", tool.id)
                .put("result", result.id)
        writeSynced(marker, facts.toString())
        writeSynced(pidMarker, Process.myPid().toString())
        assertEquals(Process.myPid(), pidMarker.readText().toInt())
        Process.killProcess(Process.myPid())
        error("Setup must terminate its own process")
    }

    private suspend fun verify(peer: String) {
        val facts = JSONObject(marker.readText())
        assertEquals(facts.getString("peer"), peer)
        val setupPid = pidMarker.readText().toInt()
        assertTrue(setupPid > 0)
        assertEquals(facts.getInt("pid"), setupPid)
        assertNotEquals(setupPid, Process.myPid())
        val session = facts.getString("session")
        val turn = facts.getString("turn")
        val before = facts.getInt("requests")
        assertEquals(2, before)
        assertEquals(before, requests(peer))
        assertRecovered(facts)
        repeat(2) {
            chat.closeSession()
            compose.waitUntil(10_000) { chat.screen.value.openSessionId == null }
            chat.openSession(session)
            compose.waitUntil(15_000) {
                val screen = chat.screen.value
                screen.openSessionId == session && screen.activeTurn?.id == turn && !screen.preparingDraft
            }
            assertEquals(
                turn,
                storage.turns
                    .listBySession(session)
                    .single()
                    .id,
            )
            assertRecovered(facts)
            assertEquals(before, requests(peer))
        }
        // Interrupted turns admit a fresh user submission. The retry button is for FAILED turns.
        submit(session)
        compose.waitUntil(30_000) {
            storage.turns.listBySession(session).any { it.id != turn && it.state == "COMPLETED" }
        }
        val fresh = storage.turns.listBySession(session).single { it.id != turn }
        val model = storage.modelCalls.listByTurn(fresh.id).single()
        assertEquals("COMPLETED", model.state)
        assertTrue(storage.modelCalls.listByTurn(turn).none { it.id == model.id })
        assertTrue(storage.toolCalls.listByTurn(fresh.id).isEmpty())
        assertTrue(
            storage.messages.listBySession(session).any {
                it.turnId == fresh.id && it.role == "ASSISTANT" && storage.messages.readContent(it) == "fixture answer"
            },
        )
        assertRecovered(facts)
        assertEquals(before + 1, requests(peer))
        chat.closeSession()
        storage.sessions.archive(session, System.currentTimeMillis())
        c.providerService.delete(facts.getString("provider"))
        check(marker.delete())
    }

    private fun assertRecovered(facts: JSONObject) {
        val turn = facts.getString("turn")
        assertEquals("INTERRUPTED", storage.turns.resolve(turn).state)
        val models = storage.modelCalls.listByTurn(turn)
        assertEquals(listOf("first", "failed", "next").map(facts::getString), models.map { it.id })
        assertEquals(listOf("COMPLETED", "FAILED", "INTERRUPTED"), models.map { it.state })
        assertEquals(facts.getString("failureFacts"), checkedFailureFacts(turn, facts.getString("failed")))
        val tool = storage.toolCalls.listByTurn(turn).single()
        assertEquals(facts.getString("tool"), tool.id)
        assertEquals("COMPLETED", tool.state)
        assertEquals(facts.getString("result"), storage.toolResults.byToolCall(tool.id)?.id)
    }

    private fun checkedFailureFacts(
        turn: String,
        failedId: String,
    ): String {
        val call = storage.modelCalls.resolve(failedId)
        assertEquals(turn, call.turnId)
        assertEquals("FAILED", call.state)
        val serialized = requireNotNull(call.failureFacts)
        val failure = JSONObject(serialized)
        assertEquals("RETRY_PLANNED", failure.getString("recoveryDecision"))
        assertEquals(1, failure.getInt("attempt"))
        assertEquals("SERVER_ERROR", failure.getString("code"))
        return serialized
    }

    private suspend fun submit(session: String) {
        val input =
            ChatSubmission(session, 0, UUID.randomUUID().toString(), "Complete the successor registration fixture.")
        assertTrue(chat.sendSubmission(input).await().outcome is ChatSubmissionOutcome.Accepted)
    }

    private fun writeSynced(
        file: File,
        text: String,
    ) = file.outputStream().use {
        it.write(text.toByteArray())
        it.fd.sync()
    }

    private fun requests(peer: String) = JSONObject(control(peer, "/__control/state", "GET")).getInt("chatCount")

    private fun control(
        peer: String,
        path: String,
        method: String,
        body: String? = null,
    ): String {
        val connection = URL(peer + path).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            check(connection.responseCode in 200..299) { "$path returned ${connection.responseCode}" }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
