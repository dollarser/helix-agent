package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import com.hilex.app.HelixApplication
import com.hilex.app.MainActivity
import com.hilex.app.openTestSessionControl
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.ReasoningEffort
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.workspace.FileScopePath
import com.hilex.provider.api.ModelCatalogResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class BuiltInRouteJourneyDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test fun solFirstTurn() = journey(BuiltInModel.SOL_MODEL_ID, false)

    @Test fun lunaOffFirstTurn() = journey(BuiltInModel.MODEL_ID, false)

    @Test fun solToolRoundTrip() = journey(BuiltInModel.SOL_MODEL_ID, true)

    @Test fun lunaOffToolRoundTrip() = journey(BuiltInModel.MODEL_ID, true)

    private val app get() = ApplicationProvider.getApplicationContext<HelixApplication>()
    private val c get() = app.appContainer

    private fun journey(
        model: String,
        tool: Boolean,
    ) = runBlocking {
        requireLiveEvaluation()
        app.account.restore()
        check(app.account.signedIn.value) { "Signed-in test account required" }
        app.awaitAppContainer()
        val provider = BuiltInModel.PROVIDER_ID
        val catalog = c.providerService.refreshModelCatalog(provider)
        check(
            catalog is ModelCatalogResult.Listed && model in catalog.models,
        ) { "Requested model missing from catalog" }
        val chat = c.chatService
        val previous = chat.runControl.value
        val session = chat.createSession("Built-in route check", provider, model)
        val nonce = UUID.randomUUID().toString()
        val binding = requireNotNull(c.storage.workspaces.binding(session))
        val relative =
            listOf(
                binding.relativePath,
                "route-${UUID.randomUUID()}.txt",
            ).filter(String::isNotBlank).joinToString("/")
        val fixture =
            c.storage.workspaces
                .managedDirectory(binding.workspaceId)
                .resolve(relative)
                .toFile()
        try {
            configureSession(session, tool)
            val prompt =
                if (tool) {
                    fixture.parentFile!!.mkdirs()
                    fixture.writeText(nonce)
                    val ref = FileScopePath(binding.workspaceId, relative).toModelReference()
                    "Use the read tool to read $ref. Reply with only the exact file contents."
                } else {
                    "Reply with exactly $nonce and nothing else."
                }
            chat.sendFixedEvalInput(session, prompt)
            val turn = awaitCompletion(session)
            verifyResult(session, turn.id, model, tool, nonce)
        } finally {
            chat.stop()
            chat.closeSession()
            if (tool) fixture.delete()
            c.runControlStore.setMode(previous.mode)
            c.runControlStore.setReasoning(previous.reasoning)
            c.runControlStore.setChatToolsEnabled(previous.chatToolsEnabled)
            c.runControlStore.setBudgets(previous.budgets)
            c.storage.deleteSessionPermanently(session)
        }
    }

    private suspend fun configureSession(
        session: String,
        tool: Boolean,
    ) {
        val chat = c.chatService
        c.sessionPermissionEdit.saveSessionConfig(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            System.currentTimeMillis(),
        )
        val mode = if (tool) AgentMode.ACT else AgentMode.CHAT
        chat.openTestSessionControl(session, mode, TurnBudgets(maxOutputTokens = 4096))
        chat.setReasoning(ReasoningEffort.OFF)
        if (!tool) chat.setChatToolsEnabled(false)
        withTimeout(10_000) {
            chat.runControl.first {
                it.reasoning == ReasoningEffort.OFF &&
                    (tool || !it.chatToolsEnabled)
            }
        }
    }

    private suspend fun awaitCompletion(session: String): com.hilex.core.storage.entity.TurnEntity {
        fun terminal() =
            c.storage.turns
                .listBySession(session)
                .singleOrNull()
                ?.let { TurnState.valueOf(it.state).isTerminal } ==
                true
        withTimeout(180_000) { while (!terminal()) delay(100) }
        val turn =
            c.storage.turns
                .listBySession(session)
                .single()
        check(turn.state == "COMPLETED") { "Turn ${turn.state}, code=${turn.errorCode}" }
        return turn
    }

    private fun verifyResult(
        session: String,
        turnId: String,
        model: String,
        tool: Boolean,
        nonce: String,
    ) {
        val rounds = c.storage.modelCalls.listByTurn(turnId)
        check(rounds.all { org.json.JSONObject(it.providerSnapshot).getString("model") == model })
        val calls = c.storage.toolCalls.listByTurn(turnId)
        if (tool) {
            check(
                rounds.size >= 2 &&
                    calls.any { call ->
                        val result = c.storage.toolResults.byToolCall(call.callId)
                        result?.verified == true && c.storage.toolResults
                            .readContent(result)
                            ?.contains(nonce) == true
                    },
            ) { "Missing verified tool result or follow-up model call" }
        } else {
            check(rounds.size == 1 && calls.isEmpty())
        }
        val answer =
            c.storage.messages
                .listBySession(session)
                .last { it.role == "ASSISTANT" && it.kind == "TEXT" }
        check(
            c.storage.messages
                .readContent(answer)
                ?.trim() == nonce,
        ) { "Final answer did not reproduce the fixture" }
    }
}
