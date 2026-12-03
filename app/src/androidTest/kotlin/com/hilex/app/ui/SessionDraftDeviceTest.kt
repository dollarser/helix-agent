package com.hilex.app.ui

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import com.helix.core.model.NormalizedEndpoint
import com.helix.core.model.ProviderProtocol
import com.helix.provider.api.ProbeOutcome
import com.hilex.app.MainActivity
import com.hilex.app.provider.LoopbackModelServer
import com.hilex.app.provider.ProviderDraft
import com.hilex.app.sendTestMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SessionDraftDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Suppress("LongMethod") // one lifecycle with guaranteed cleanup
    @Test
    fun draftSavesOnlyOnSendAndMetadataSurvivesReopen() =
        runBlocking {
            compose.resetDeterministicUiState()
            val container = compose.container()
            val chat = container.chatService
            val storage = container.storage
            LoopbackModelServer(LoopbackModelServer.Mode.OPENAI_LISTED).use { server ->
                server.start()
                val service = container.providerService
                val provider =
                    service.create(
                        ProviderDraft(
                            null,
                            "Draft fixture",
                            ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
                            NormalizedEndpoint.parse("http://127.0.0.1:${server.port}/v1"),
                            "fixture-model-a",
                            "{}",
                            false,
                        ),
                        null,
                    )
                try {
                    check(service.runConnectionTest(provider) is ProbeOutcome.Ok)
                    val before = storage.sessions.list().size
                    chat.newUnassignedDraft()
                    compose.waitUntil(10_000) { chat.screen.value.isDraft }
                    // Suspend the conversation surface while inspecting the service's closed state.
                    compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                    chat.closeSession()
                    compose.waitUntil(10_000) { chat.screen.value.openSessionId == null }
                    assertEquals(before, storage.sessions.list().size)
                    chat.newUnassignedDraft()
                    compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
                    compose.waitUntil(10_000) { chat.screen.value.isDraft }
                    chat.bindProviderToSession(provider, "fixture-model-a")
                    val owned =
                        storage.workspaces.defaultDirectory(
                            requireNotNull(chat.screen.value.openSessionId),
                            1,
                        )
                    val ownedScope =
                        com.helix.core.workspace.FileScopePath
                            .fromModelReference(owned)
                            .scopeId
                    java.nio.file.Files.createDirectories(
                        storage.workspaces.managedDirectory(ownedScope).resolve("work"),
                    )
                    chat.setSessionDirectory("scope:$ownedScope:work").await()
                    compose.waitUntil(10_000) {
                        chat.screen.value.directoryRef
                            ?.startsWith("scope:ws-") == true
                    }
                    val directory = requireNotNull(chat.screen.value.directoryRef)
                    val workspace =
                        com.helix.core.workspace.FileScopePath
                            .fromModelReference(directory)
                            .scopeId
                    assertEquals(ownedScope, workspace)
                    assertEquals("scope:$ownedScope:work", directory)
                    val id = requireNotNull(chat.screen.value.openSessionId)
                    val submission =
                        com.helix.feature.conversation.input.ChatSubmission(
                            id,
                            0,
                            java.util.UUID
                                .randomUUID()
                                .toString(),
                            "First question about a project",
                        )
                    val first = chat.sendSubmission(submission)
                    val duplicate = chat.sendSubmission(submission)
                    assertEquals(first.await().outcome, duplicate.await().outcome)
                    compose.waitUntil(20_000) { storage.sessions.list().any { it.id == id } }
                    assertEquals(before + 1, storage.sessions.list().size)
                    // This input fits the existing 48-code-point title contract.
                    assertEquals("First question about a project", storage.sessions.resolve(id).title)
                    compose.waitUntil(20_000) {
                        chat.screen.value.activeTurn
                            ?.state
                            ?.isTerminal == true
                    }
                    compose.onNodeWithTag("chat-conversation-details").performClick()
                    compose.onNodeWithTag("session-rename-open").performClick()
                    compose.onNodeWithTag("session-title").performTextReplacement("Renamed")
                    compose.onNodeWithTag("session-rename-save").performClick()
                    compose.waitUntil(10_000) { storage.sessions.resolve(id).title == "Renamed" }
                    chat.closeSession()
                    chat.openSession(id)
                    compose.waitUntil(10_000) { chat.screen.value.sessionTitle == "Renamed" }
                    assertEquals(directory, chat.screen.value.directoryRef)
                    assertEquals(1, storage.turns.listBySession(id).size)
                } finally {
                    chat.stop()
                    chat.closeSession()
                    service.delete(provider)
                }
            }
        }
}
