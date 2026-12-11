package com.hilex.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.eval.builtInEvaluationProvider
import com.hilex.app.eval.finishOwnedSkillModelRun
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.test.requireSessionApproval
import com.hilex.core.model.AgentMode
import com.hilex.core.model.TurnBudgets
import com.hilex.core.model.TurnState
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files

/** Explicit opt-in real model test; approves only writing its newly owned draft manifest. */
class SkillCreatorModelDeviceTest {
    @get:Rule val activity = ActivityScenarioRule(MainActivity::class.java)

    @Test
    fun realModelWritesAndValidatesDraft() =
        runBlocking {
            val arguments = InstrumentationRegistry.getArguments()
            assumeTrue(arguments.getString("skillCreatorModel") == "true")
            val model = BuiltInModel.MODEL_ID
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val container = app.appContainer
            val name = "model-skill-${java.util.UUID.randomUUID()}"
            val directory = app.filesDir.toPath().resolve("workspaces/app/work/skills/$name")
            Files.createDirectories(directory)
            val path = "scope:app:work/skills/$name"
            val chat = container.chatService
            val previousSession = chat.screen.value.openSessionId
            var session: String? = null
            try {
                val provider = builtInEvaluationProvider()
                val ownedSession = chat.createSession("Skill Creator evaluation", provider, model)
                container.storage.requireSessionApproval(ownedSession)
                session = ownedSession
                val budgets = TurnBudgets(maxOutputTokens = 32768)
                chat.openTestSessionControl(ownedSession, AgentMode.ACT, budgets)
                chat.sendTestMessage(
                    ownedSession,
                    "Create a useful Skill for summarizing a local text file. Use write to create $path/SKILL.md. " +
                        "Its YAML name must be $name, with description and Markdown instructions. The parent exists. " +
                        "Then call skills_preview on $path and fix any errors. " +
                        "Do not install, enable or use external tools.",
                )
                awaitCreatedDraft(container, ownedSession, path)
                assertEquals(name, requireNotNull(container.skillAuthoringService).preview(path).name)
            } finally {
                finishOwnedSkillModelRun(container, session, directory, name, previousSession)
            }
        }

    @Suppress("NestedBlockDepth") // Polling stored approvals and terminal outcomes without replay.
    private fun awaitCreatedDraft(
        container: AppContainer,
        session: String,
        path: String,
    ) {
        val deadline = android.os.SystemClock.elapsedRealtime() + 180000
        var complete = false
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            val turn =
                container.storage.turns
                    .listBySession(session)
                    .lastOrNull()
            if (turn != null) {
                container.storage.toolCalls
                    .listByTurn(turn.id)
                    .filter { it.state == "AWAITING_APPROVAL" }
                    .forEach { call ->
                        val approval = container.storage.approvals.byToolCall(call.callId)
                        if (approval != null) {
                            val target =
                                Json
                                    .parseToJsonElement(
                                        call.argsJson,
                                    ).jsonObject["path"]
                                    ?.jsonPrimitive
                                    ?.content
                            if (call.name == "write" &&
                                target == "$path/SKILL.md"
                            ) {
                                container.chatService.approveApproval(approval.id)
                            } else {
                                container.chatService.denyApproval(approval.id)
                            }
                        }
                    }
                if (TurnState.valueOf(turn.state).isTerminal) {
                    val calls = container.storage.toolCalls.listByTurn(turn.id)
                    assertTrue(
                        "turn=${turn.state}; error=${turn.errorCode}; calls=${calls.map { it.name to it.state }}",
                        calls.any {
                            it.name ==
                                "write" &&
                                it.state == "COMPLETED"
                        },
                    )
                    assertTrue(
                        "turn=${turn.state}; error=${turn.errorCode}; calls=${calls.map { it.name to it.state }}",
                        calls.any {
                            it.name ==
                                "skills_preview" &&
                                it.state == "COMPLETED"
                        },
                    )
                    complete = true
                    break
                }
            }
            Thread.sleep(100)
        }
        assertTrue("real model turn must finish", complete)
    }
}
