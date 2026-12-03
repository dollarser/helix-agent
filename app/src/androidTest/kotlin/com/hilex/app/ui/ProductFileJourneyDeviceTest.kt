package com.hilex.app.ui

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.helix.core.model.AgentMode
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.helix.core.model.SessionPermissionMode
import com.helix.core.model.TurnState
import com.helix.core.policy.SessionPermissionConfig
import com.helix.provider.api.ProbeOutcome
import com.hilex.app.AppContainer
import com.hilex.app.MainActivity
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.provider.ScriptedTaskModelServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID

/** A deterministic model fixture, real chat/dispatcher/files/UI. This is not model-quality evaluation. */
class ProductFileJourneyDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun readsMaterialModifiesFileAndOpensVerifiedArtifactWithoutExtraModelCalls() =
        journey(
            SessionPermissionMode.FULL_ACCESS,
            "readsMaterialModifiesFileAndOpensVerifiedArtifactWithoutExtraModelCalls",
        )

    @Test
    fun workspaceTrustedCompletesTheSameFileTaskWithoutApprovalCards() =
        journey(SessionPermissionMode.WORKSPACE_TRUSTED, "workspaceTrustedCompletesTheSameFileTaskWithoutApprovalCards")

    @Test
    fun approvalRequiredApprovesTheMutationOnceThenOpensItsArtifact() =
        journey(SessionPermissionMode.APPROVAL_REQUIRED, "approvalRequiredApprovesTheMutationOnceThenOpensItsArtifact")

    @Test
    fun customWorkspaceCopyCompletesTheFileTaskWithoutApprovalCards() =
        journey(SessionPermissionMode.CUSTOM, "customWorkspaceCopyCompletesTheFileTaskWithoutApprovalCards")

    @Test
    fun singleEditPreservesUnseenUserChange() =
        journey(SessionPermissionMode.FULL_ACCESS, "singleEditPreservesUnseenUserChange", hashlessEdit = true)

    @Test
    @Suppress("LongMethod") // Verify the persisted and model-visible pages from one chat submission.
    fun readDotReturnsTheSelectedDirectoryToTheModel() =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            ScriptedTaskModelServer().use { server ->
                server.start()
                val provider = createProvider(container, server.port)
                val session = chat.createSession("Directory read", provider, ScriptedTaskModelServer.MODEL_ID)
                try {
                    val binding = requireNotNull(storage.workspaces.binding(session))
                    val selected = "read-${UUID.randomUUID()}"
                    val folder =
                        storage.workspaces
                            .managedDirectory(binding.workspaceId)
                            .resolve(selected)
                            .toFile()
                    check(folder.mkdir())
                    folder.resolve("first.txt").writeText("private fixture bytes")
                    check(folder.resolve("second").mkdir())
                    val path = "scope:${binding.workspaceId}:$selected"
                    assertTrue(chat.setSessionDirectory(path, session).await())
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                        System.currentTimeMillis(),
                    )
                    chat.openSession(session)
                    chat.setMode(AgentMode.ACT)
                    chat.setChatToolsEnabled(true)
                    compose.waitUntil(10_000) {
                        chat.screen.value.openSessionId == session &&
                            storage.sessionRunControls.forSession(session)?.let {
                                it.mode == AgentMode.ACT && it.chatToolsEnabled
                            } == true
                    }
                    server.arm(
                        listOf(
                            ScriptedTaskModelServer.Step("read") { """{"path":".","maxEntries":1}""" },
                            ScriptedTaskModelServer.Step("read") { """{"path":".","offset":1,"maxEntries":1}""" },
                        ),
                    )
                    compose.onNodeWithTag("chat-input").performTextInput("List this folder.")
                    compose.onNodeWithTag("chat-send").performClick()
                    compose.waitUntil(45_000) {
                        storage.turns.listBySession(session).any { TurnState.valueOf(it.state).isTerminal }
                    }
                    val turn = storage.turns.listBySession(session).single()
                    assertEquals("COMPLETED", turn.state)
                    val reads = storage.toolCalls.listByTurn(turn.id).filter { it.name == "read" }
                    assertEquals(2, reads.size)
                    reads.forEachIndexed { index, call ->
                        assertEquals("COMPLETED", call.state)
                        assertEquals(path, JSONObject(call.argsJson).getString("path"))
                        val result = requireNotNull(storage.toolResults.byToolCall(call.id))
                        assertTrue(result.verified)
                        val page = JSONObject(requireNotNull(storage.toolResults.readContent(result)))
                        assertEquals("directory", page.getString("type"))
                        assertEquals(path, page.getString("path"))
                        assertEquals(index, page.getInt("offset"))
                        assertEquals(index + 1, page.getInt("nextOffset"))
                        assertEquals(index == 1, page.getBoolean("eof"))
                        val entries = page.getJSONArray("entries")
                        assertEquals(1, entries.length())
                        assertEquals(listOf("first.txt", "second")[index], entries.getString(0))
                    }
                    val delivered = requireNotNull(server.finalToolContent)
                    assertTrue(delivered.startsWith("[SUCCEEDED] "))
                    val content = delivered.removePrefix("[SUCCEEDED] ").substringBeforeLast("\nDelivery facts: ")
                    val page = JSONObject(content)
                    assertEquals(".", page.getString("path"))
                    assertEquals("second", page.getJSONArray("entries").getString(0))
                } finally {
                    chat.stop()
                    compose.waitUntil(10_000) { !chat.screen.value.isSending }
                    chat.closeSession()
                    storage.deleteSessionPermanently(session)
                    container.providerService.delete(provider)
                }
            }
        }

    @Suppress("LongMethod") // One measured user journey, with all owned fixture cleanup in finally.
    private fun journey(mode: SessionPermissionMode, method: String, hashlessEdit: Boolean = false) =
        runBlocking<Unit> {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val previous = chat.runControl.value
            val relative = "output/product-${UUID.randomUUID()}.txt"
            ScriptedTaskModelServer().use { server ->
                server.start()
                val provider = createProvider(container, server.port)
                val session = chat.createSession("Product file journey", provider, ScriptedTaskModelServer.MODEL_ID)
                val binding = requireNotNull(container.storage.workspaces.binding(session))
                val file =
                    container.storage.workspaces
                        .managedDirectory(binding.workspaceId)
                        .resolve(relative)
                        .toFile()
                check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
                file.writeText(if (hashlessEdit) "previous source material\n" else "source material\n")
                try {
                    val config =
                        if (mode == SessionPermissionMode.CUSTOM) {
                            SessionPermissionConfig.custom(
                                SessionPermissionConfig.copyPreset(SessionPermissionMode.WORKSPACE_TRUSTED),
                            )
                        } else {
                            SessionPermissionConfig.of(mode)
                        }
                    container.sessionPermissionEdit.saveSessionConfig(
                        session,
                        config,
                        System.currentTimeMillis(),
                    )
                    val permissionBefore = container.sessionPermissionEdit.activeConfigFor(session)
                    chat.openSession(session)
                    chat.setMode(AgentMode.ACT)
                    chat.setChatToolsEnabled(true)
                    compose.waitUntil(10_000) {
                        chat.screen.value.openSessionId == session &&
                            container.storage.sessionRunControls.forSession(session)?.let {
                                it.mode == AgentMode.ACT && it.chatToolsEnabled
                            } == true
                    }
                    val path = "scope:${binding.workspaceId}:$relative"
                    server.arm(
                        buildList {
                            val read =
                                ScriptedTaskModelServer.Step(
                                    "read",
                                ) { JSONObject().put("path", path).toString() }
                            add(read)
                            add(mutation(path, hashlessEdit, file))
                            add(read)
                        },
                        "The reviewed result is ready.",
                    )
                    var steps = 0
                    compose.waitUntil(10000) {
                        compose.onAllNodesWithTag("chat-input").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose
                        .onNodeWithTag("chat-input")
                        .performTextInput("Read the material, update it, and show the result.")
                    steps++
                    compose.onNodeWithTag("chat-send").performClick()
                    steps++
                    if (mode == SessionPermissionMode.APPROVAL_REQUIRED) {
                        compose.waitUntil(30000) {
                            container.storage.turns
                                .listBySession(session)
                                .flatMap { container.storage.toolCalls.listByTurn(it.id) }
                                .any { container.storage.approvals.byToolCall(it.id) != null }
                        }
                        val pendingTurn =
                            container.storage.turns
                                .listBySession(session)
                                .single()
                        val approval =
                            container.storage.toolCalls
                                .listByTurn(pendingTurn.id)
                                .mapNotNull { container.storage.approvals.byToolCall(it.id) }
                                .single()
                        val tag = "approval-approve-${approval.id}"
                        compose.onNodeWithTag("chat-timeline").performScrollToNode(hasTestTag(tag))
                        compose.onNodeWithTag(tag).performClick()
                        steps++
                    }
                    compose.waitUntil(45000) {
                        container.storage.turns
                            .listBySession(session)
                            .any { TurnState.valueOf(it.state).isTerminal }
                    }
                    val turn =
                        container.storage.turns
                            .listBySession(session)
                            .single()
                    assertEquals("COMPLETED", turn.state)
                    val calls = container.storage.toolCalls.listByTurn(turn.id)
                    if (hashlessEdit) {
                        assertHashlessEdit(container, calls)
                    } else {
                        assertEquals(listOf("read", "write", "read"), calls.map { it.name })
                        val publicArgs = JSONObject(calls[1].argsJson)
                        assertTrue(!publicArgs.has("expectedSha256") && !publicArgs.has("observedFileVersion"))
                        val observed = "source material\n".toByteArray()
                        val digest =
                            java.security.MessageDigest
                                .getInstance("SHA-256")
                                .digest(observed)
                        val expected =
                            com.helix.core.model.Hex
                                .encode(digest)
                        val result = requireNotNull(container.storage.toolResults.byToolCall(calls[1].id))
                        val receipt = JSONObject(requireNotNull(container.storage.toolResults.readContent(result)))
                        assertTrue(result.verified)
                        assertEquals(expected, receipt.getString("previousSha256"))
                    }
                    assertTrue(
                        "Unexpected call states: ${calls.map { it.name to it.state }}",
                        calls.all {
                            it.state ==
                                "COMPLETED"
                        },
                    )
                    val approvals = calls.count { container.storage.approvals.byToolCall(it.id) != null }
                    assertEquals(
                        "Unexpected repeated or missing approval card",
                        if (mode == SessionPermissionMode.APPROVAL_REQUIRED) 1 else 0,
                        approvals,
                    )
                    val prefix = if (hashlessEdit) "user changed " else ""
                    assertEquals("${prefix}source material\nreviewed result\n", file.readText())
                    val result = requireNotNull(container.storage.toolResults.byToolCall(calls.last().id))
                    val resultContent = requireNotNull(container.storage.toolResults.readContent(result))
                    assertTrue(resultContent.contains("reviewed result"))
                    val modelCallsBeforeOpen =
                        container.storage.modelCalls
                            .listByTurn(turn.id)
                            .size
                    val artifact =
                        container.storage.artifacts
                            .listByTurn(turn.id)
                            .single { it.relativePath == path }
                    compose.navigateTo("artifacts")
                    steps += 2
                    compose.waitUntil(10000) {
                        compose.onAllNodesWithTag("artifact-file-row-${artifact.id}").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("artifact-file-row-${artifact.id}").performScrollTo().performClick()
                    steps++
                    compose.waitUntil(10000) {
                        compose
                            .onAllNodesWithTag("artifact-file-preview", useUnmergedTree = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    compose
                        .onNodeWithTag("artifact-file-preview", useUnmergedTree = true)
                        .assertTextContains("reviewed result", substring = true)
                    assertEquals(
                        modelCallsBeforeOpen,
                        container.storage.modelCalls
                            .listByTurn(turn.id)
                            .size,
                    )
                    assertEquals(permissionBefore, container.sessionPermissionEdit.activeConfigFor(session))
                    android.util.Log.i(
                        "HelixAcceptance",
                        JSONObject()
                            .put("test_class", this@ProductFileJourneyDeviceTest.javaClass.name)
                            .put("test_method", method)
                            .put(
                                "metrics",
                                JSONObject()
                                    .put("user_steps", steps)
                                    .put("approval_cards", approvals)
                                    .put("artifact_openable", true)
                                    .put("extra_model_calls_on_open", 0)
                                    .put("write_executions", calls.count { it.name == "write" }),
                            ).toString(),
                    )
                } finally {
                    container.storage.turns
                        .listBySession(session)
                        .forEach { chat.stopTurn(it.id) }
                    compose.waitUntil(10000) { !chat.screen.value.isSending }
                    compose.waitUntil(10000) {
                        container.storage.turns
                            .listBySession(session)
                            .all { TurnState.valueOf(it.state).isTerminal }
                    }
                    chat.closeSession()
                    chat.setMode(previous.mode)
                    chat.setChatToolsEnabled(previous.chatToolsEnabled)
                    chat.setTurnBudgets(previous.budgets)
                    container.storage.deleteSessionPermanently(session)
                    container.providerService.delete(provider)
                    file.delete()
                }
            }
        }

    private fun mutation(
        path: String,
        hashlessEdit: Boolean,
        file: File,
    ): ScriptedTaskModelServer.Step =
        if (hashlessEdit) {
            ScriptedTaskModelServer.Step("edit") {
                file.writeText("user changed source material\n")
                JSONObject()
                    .put("path", path)
                    .put("oldText", "source material")
                    .put("newText", "source material\nreviewed result")
                    .toString()
            }
        } else {
            ScriptedTaskModelServer.Step("write") {
                JSONObject()
                    .put("path", path)
                    .put("content", "source material\nreviewed result\n")
                    .put("overwrite", true)
                    .toString()
            }
        }

    private fun assertHashlessEdit(
        container: AppContainer,
        calls: List<com.helix.core.storage.entity.ToolCallEntity>,
    ) {
        val task = calls.filterNot { it.name == "tools_search" }
        assertEquals(listOf("read", "edit", "read"), task.map { it.name })
        val first = requireNotNull(container.storage.toolResults.byToolCall(task.first().id))
        val firstView = JSONObject(requireNotNull(container.storage.toolResults.readContent(first)))
        assertEquals("previous source material\n", firstView.getString("text"))
        assertTrue(first.verified)
        assertTrue(!JSONObject(task[1].argsJson).has("expectedSha256"))
    }

    private suspend fun createProvider(
        container: AppContainer,
        port: Int,
    ): String {
        val id =
            container.providerService.create(
                ProviderDraft(
                    null,
                    "Product fixture",
                    ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                    NormalizedEndpoint.parse("http://127.0.0.1:$port/v1"),
                    ScriptedTaskModelServer.MODEL_ID,
                    "{}",
                    false,
                ),
                null,
            )
        assertTrue(container.providerService.runConnectionTest(id) is ProbeOutcome.Ok)
        return id
    }
}
