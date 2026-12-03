package com.hilex.app.chat

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.helix.core.agent.RunControlConfig
import com.helix.core.model.ReasoningEffort
import com.helix.core.model.TurnState
import com.helix.core.storage.HelixStorage
import com.helix.core.workspace.ScopeRootResolver
import com.helix.feature.conversation.application.ChatService
import com.helix.feature.conversation.application.ConversationLaunchStore
import com.helix.feature.conversation.presentation.ComposerModelMenu
import com.helix.feature.conversation.presentation.SessionModelSelectionResult
import com.helix.feature.conversation.presentation.SessionModelSelectionSnapshot
import com.helix.feature.files.AttachmentImporter
import com.helix.feature.files.SafImportPipeline
import com.helix.feature.files.SafSourceOpener
import com.helix.provider.api.wire.WireClient
import com.helix.provider.api.wire.WireRequest
import com.helix.provider.api.wire.WireResponse
import com.hilex.app.HelixApplication
import com.hilex.app.composition.ConversationComposition
import com.hilex.app.infrastructure.chat.AttachmentStagingSupport
import com.hilex.app.infrastructure.conversation.LineConversationLaunchStore
import com.hilex.app.infrastructure.conversation.conversationModelSources
import com.hilex.app.internal.InMemoryLineStore
import com.hilex.app.profile.ChannelSafetyProfileStore
import com.hilex.app.projects.createProjectFixture
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.provider.BuiltInModelCatalog
import com.hilex.app.provider.BuiltInModelRegistration
import com.hilex.app.provider.ProviderFactory
import com.hilex.app.provider.ProviderService
import com.hilex.app.provider.ProviderTestStatusStore
import com.hilex.app.sendTestMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Production ChatService + isolated Room + scripted wire. Never changes installed user records. */
class ModelPickerPersistenceDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anActiveTurnRejectsSaveWithoutChangingTheRequestOrStoredSelection() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.open()
                assertEquals(
                    SessionModelSelectionResult.APPLIED,
                    f.chat
                        .requestSessionModelSelection(
                            "saved",
                            BuiltInModel.PROVIDER_ID,
                            BuiltInModel.MODEL_ID,
                            ReasoningEffort.LOW,
                        ).await(),
                )
                val before = f.storage.sessions.resolve("saved")
                val controls = f.storage.sessionRunControls.forSession("saved")
                f.wire.script(stalledResponse("event: response.output_text.delta\ndata: {\"delta\":\"waiting\"}\n\n"))
                f.chat.sendTestMessage("Isolated stalled fixture")
                val running =
                    withTimeout(15_000) {
                        f.chat.screen.first {
                            it.activeTurn?.state?.isTerminal == true ||
                                (it.activeTurn?.state?.isTerminal == false && f.wire.callCount == 1)
                        }
                    }
                assertFalse(
                    "Unexpected terminal: ${running.activeTurn?.errorLabel}; wire=${f.wire.callCount}",
                    running.activeTurn?.state?.isTerminal == true,
                )
                assertEquals(
                    SessionModelSelectionResult.BUSY,
                    f.chat
                        .requestSessionModelSelection(
                            "saved",
                            BuiltInModel.PROVIDER_ID,
                            BuiltInModel.MODEL_ID,
                            ReasoningEffort.HIGH,
                        ).await(),
                )
                assertEquals(
                    before.modelId,
                    f.storage.sessions
                        .resolve("saved")
                        .modelId,
                )
                assertEquals(controls, f.storage.sessionRunControls.forSession("saved"))
                val body = Json.parseToJsonElement(f.wire.lastRequestBody).jsonObject
                assertEquals(
                    "low",
                    body["reasoning"]
                        ?.jsonObject
                        ?.get("effort")
                        ?.jsonPrimitive
                        ?.content,
                )
                f.chat.stop(running.activeTurn!!.id)
                withTimeout(10_000) { f.chat.screen.first { it.activeTurn?.state?.isTerminal == true } }
            }
        }

    @Test fun saveCommitsModelAndReasoningTogetherAndTheNextRequestUsesThem() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.open()
                val receipt = AtomicReference<SessionModelSelectionResult?>()
                showPicker(f) { receipt.set(it) }
                val before = f.storage.sessions.resolve("saved")
                compose.onNodeWithTag("chat-model-menu").performClick()
                val modelTag = "chat-model-${BuiltInModel.PROVIDER_ID}-${BuiltInModel.MODEL_ID}"
                compose.onNodeWithTag(modelTag).performClick()
                compose.onNodeWithTag("chat-reasoning-menu").performClick()
                compose.onNodeWithTag("chat-reasoning-high").performClick()
                assertEquals(before, f.storage.sessions.resolve("saved"))
                assertEquals(ReasoningEffort.OFF, f.chat.runControl.value.reasoning)
                assertEquals(0, f.wire.callCount)
                compose.onNodeWithTag("chat-model-picker-save").performClick()
                compose.waitUntil(10_000) { receipt.get() != null }
                assertEquals(SessionModelSelectionResult.APPLIED, receipt.get())
                assertEquals(ReasoningEffort.HIGH, f.chat.runControl.value.reasoning)
                assertEquals(
                    BuiltInModel.MODEL_ID,
                    f.storage.sessions
                        .resolve("saved")
                        .modelId,
                )
                assertEquals(
                    ReasoningEffort.HIGH,
                    f.storage.sessionRunControls
                        .forSession("saved")
                        ?.reasoning,
                )
                f.chat.closeSession()
                f.open()
                assertEquals(ReasoningEffort.HIGH, f.chat.runControl.value.reasoning)
                f.wire.script(sseResponse(lunaTextResponseStream()))
                f.chat.sendTestMessage("Fixture request, no external inference")
                val terminal = withTimeout(15_000) { f.chat.screen.first { it.activeTurn?.state?.isTerminal == true } }
                assertEquals(
                    "Model failure: ${terminal.activeTurn?.errorLabel}; wire=${f.wire.callCount}",
                    TurnState.COMPLETED,
                    terminal.activeTurn?.state,
                )
                val body = Json.parseToJsonElement(f.wire.lastRequestBody).jsonObject
                assertEquals(BuiltInModel.MODEL_ID, body["model"]?.jsonPrimitive?.content)
                assertEquals(
                    "high",
                    body["reasoning"]
                        ?.jsonObject
                        ?.get("effort")
                        ?.jsonPrimitive
                        ?.content,
                )
                assertEquals(1, f.wire.callCount)
            }
        }

    @Test fun staleSaveAndUnknownEffortAreRejectedWithoutOverwritingOtherSettings() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.open()
                val id = "saved"
                val provider = BuiltInModel.PROVIDER_ID
                val model = BuiltInModel.MODEL_ID
                val expected = SessionModelSelectionSnapshot(provider, "future", ReasoningEffort.OFF)
                val low =
                    f.chat
                        .requestSessionModelSelection(
                            id,
                            provider,
                            model,
                            ReasoningEffort.LOW,
                            expected,
                        ).await()
                assertEquals(SessionModelSelectionResult.APPLIED, low)
                val stale =
                    f.chat
                        .requestSessionModelSelection(
                            id,
                            provider,
                            model,
                            ReasoningEffort.HIGH,
                            expected,
                        ).await()
                assertEquals(SessionModelSelectionResult.SETTINGS_CHANGED, stale)
                assertEquals(
                    ReasoningEffort.LOW,
                    f.storage.sessionRunControls
                        .forSession(id)
                        ?.reasoning,
                )
                val unknown =
                    f.chat
                        .requestSessionModelSelection(
                            id,
                            provider,
                            "future",
                            ReasoningEffort.HIGH,
                        ).await()
                assertEquals(SessionModelSelectionResult.SETTINGS_CHANGED, unknown)
                assertEquals(
                    model,
                    f.storage.sessions
                        .resolve(id)
                        .modelId,
                )
                assertEquals(0, f.wire.callCount)
            }
        }

    @Test fun savePreservesOtherCurrentRunControls() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.open()
                val id = "saved"
                val provider = BuiltInModel.PROVIDER_ID
                val model = BuiltInModel.MODEL_ID
                f.chat.setChatToolsEnabled(false)
                withTimeout(10_000) { f.chat.runControl.first { !it.chatToolsEnabled } }
                val controls = f.chat.runControl.value
                val medium =
                    f.chat
                        .requestSessionModelSelection(
                            id,
                            provider,
                            model,
                            ReasoningEffort.MEDIUM,
                        ).await()
                assertEquals(SessionModelSelectionResult.APPLIED, medium)
                assertEquals(controls.copy(reasoning = ReasoningEffort.MEDIUM), f.chat.runControl.value)
                assertFalse(
                    f.storage.sessionRunControls
                        .forSession(id)!!
                        .chatToolsEnabled,
                )
                assertEquals(0, f.wire.callCount)
            }
        }

    @Test fun globalDraftRemembersOnlyTheFirstSendAndExplicitNoneDoesNotRetargetIt() =
        runBlocking<Unit> {
            val unavailable = AtomicReference<String?>()
            Fixture { reference ->
                check(reference != unavailable.get()) { "Synthetic unavailable project directory" }
                reference
            }.use { f ->
                f.open()
                val project = f.storage.createProjectFixture("Remembered")
                assertTrue(f.chat.selectConversationProject("saved", project))
                val directory =
                    requireNotNull(
                        f.storage.sessions
                            .resolve("saved")
                            .directoryRef,
                    )
                val custom = f.storage.workspaces.defaultDirectory("custom-fixture", 1000)
                f.storage.sessions.updateDetails("saved", "custom", custom)
                assertEquals(
                    SessionModelSelectionResult.APPLIED,
                    f.chat
                        .requestSessionModelSelection(
                            "saved",
                            BuiltInModel.PROVIDER_ID,
                            BuiltInModel.MODEL_ID,
                            ReasoningEffort.LOW,
                        ).await(),
                )
                f.wire.script(sseResponse(lunaTextResponseStream()))
                f.chat.sendTestMessage("First user input in the project")
                withTimeout(15_000) { f.chat.screen.first { it.activeTurn?.state == TurnState.COMPLETED } }
                val global = requireNotNull(f.chat.newGlobalDraft("saved"))
                val draft = withTimeout(10_000) { f.chat.screen.first { it.openSessionId == global } }
                assertEquals(project, draft.projectId)
                assertEquals(directory, draft.directoryRef)
                val none = requireNotNull(f.chat.newProjectDraft(null, global))
                val unassigned = withTimeout(10_000) { f.chat.screen.first { it.openSessionId == none } }
                assertNull(unassigned.projectId)
                assertNull(unassigned.directoryRef)
                assertNull(f.chat.newGlobalDraft(none) { false })
                unavailable.set(directory)
                assertThrows(IllegalStateException::class.java) { runBlocking { f.chat.newGlobalDraft(none) } }
                assertTrue(f.chat.isCurrentConversation(none))
                unavailable.set(null)
                val again = requireNotNull(f.chat.newGlobalDraft(none))
                assertEquals(
                    project,
                    withTimeout(10_000) { f.chat.screen.first { it.openSessionId == again } }.projectId,
                )
            }
        }

    @Test fun savedDraftRemainsEphemeralUntilExistingMaterializationAndKeepsReasoning() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.ready()
                f.chat.newUnassignedDraft()
                val draft =
                    withTimeout(10_000) {
                        f.chat.screen.first { it.isDraft && it.openSessionId != null }
                    }
                val id = requireNotNull(draft.openSessionId)
                val snapshot =
                    SessionModelSelectionSnapshot(
                        draft.selectedModel?.providerId,
                        draft.selectedModel?.model,
                        f.chat.runControl.value.reasoning,
                    )
                val result =
                    f.chat
                        .requestSessionModelSelection(
                            id,
                            BuiltInModel.PROVIDER_ID,
                            BuiltInModel.MODEL_ID,
                            ReasoningEffort.MEDIUM,
                            snapshot,
                        ).await()
                assertEquals(SessionModelSelectionResult.APPLIED, result)
                assertNull(f.storage.sessions.find(id))
                assertEquals(ReasoningEffort.MEDIUM, f.chat.runControl.value.reasoning)
                assertEquals(id, f.chat.materializeDraftSession(id))
                assertEquals(
                    BuiltInModel.MODEL_ID,
                    f.storage.sessions
                        .resolve(id)
                        .modelId,
                )
                assertEquals(
                    ReasoningEffort.MEDIUM,
                    f.storage.sessionRunControls
                        .forSession(id)
                        ?.reasoning,
                )
                assertEquals(
                    BuiltInModel.PROVIDER_ID to BuiltInModel.MODEL_ID,
                    LineConversationLaunchStore(f.preferences).draftModel(),
                )
                assertEquals(0, f.wire.callCount)
            }
        }

    @Test fun deletedSourceCanBeReplacedUsingTheDisplayedPicker() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.ready()
                f.storage.sessions.create("orphan", "Deleted source", null, "retained-model", 1)
                f.chat.openSession("orphan")
                withTimeout(10_000) {
                    f.chat.screen.first {
                        it.openSessionId == "orphan" &&
                            it.modelBindingIssue ==
                            com.helix.feature.conversation.presentation.ProviderBindingIssue.SOURCE_DELETED
                    }
                }
                val staleDisplay = f.chat.screen.value
                assertEquals(
                    SessionModelSelectionResult.SETTINGS_CHANGED,
                    f.chat
                        .requestSessionModelSelection(
                            "orphan",
                            BuiltInModel.PROVIDER_ID,
                            BuiltInModel.MODEL_ID,
                            expected =
                                SessionModelSelectionSnapshot(
                                    staleDisplay.selectedModel?.providerId,
                                    staleDisplay.selectedModel?.model,
                                    f.chat.runControl.value.reasoning,
                                ),
                        ).await(),
                )
                val receipt = AtomicReference<SessionModelSelectionResult?>()
                showPicker(f) { receipt.set(it) }
                compose.onNodeWithTag("chat-model-menu").performClick()
                compose.onNodeWithTag("chat-model-${BuiltInModel.PROVIDER_ID}-${BuiltInModel.MODEL_ID}").performClick()
                compose.onNodeWithTag("chat-model-picker-save").performClick()
                compose.waitUntil(10_000) { receipt.get() != null }
                assertEquals(SessionModelSelectionResult.APPLIED, receipt.get())
                assertEquals(
                    BuiltInModel.PROVIDER_ID,
                    f.storage.sessions
                        .resolve("orphan")
                        .providerId,
                )
                assertEquals(
                    BuiltInModel.MODEL_ID,
                    f.storage.sessions
                        .resolve("orphan")
                        .modelId,
                )
                assertEquals(0, f.wire.callCount)
            }
        }

    @Test fun restoredDraftWithMissingSourceCanSaveANewModelWithoutMaterializing() =
        runBlocking<Unit> {
            Fixture().use { f ->
                f.ready()
                f.chat.closeSession()
                LineConversationLaunchStore(f.preferences).selectDraftModel("missing-fixture-source", "retained-model")
                f.chat.newUnassignedDraft()
                val draft =
                    withTimeout(10_000) {
                        f.chat.screen.first {
                            it.isDraft &&
                                it.modelBindingIssue ==
                                com.helix.feature.conversation.presentation.ProviderBindingIssue.SOURCE_DELETED
                        }
                    }
                val id = requireNotNull(draft.openSessionId)
                assertEquals("missing-fixture-source", draft.modelSelectionSnapshot?.providerId)
                assertEquals("retained-model", draft.modelSelectionSnapshot?.modelId)
                assertEquals(
                    SessionModelSelectionResult.APPLIED,
                    f.chat
                        .requestSessionModelSelection(
                            id,
                            BuiltInModel.PROVIDER_ID,
                            BuiltInModel.MODEL_ID,
                            expected = draft.modelSelectionSnapshot,
                        ).await(),
                )
                assertNull(f.storage.sessions.find(id))
                assertEquals(0, f.wire.callCount)
            }
        }

    private fun showPicker(
        f: Fixture,
        onSaved: (SessionModelSelectionResult) -> Unit,
    ) {
        compose.setContent {
            val screen by f.chat.screen.collectAsState()
            val control by f.chat.runControl.collectAsState()
            val rows by f.providers.rows.collectAsState()
            MaterialTheme {
                ComposerModelMenu(
                    rows.conversationModelSources(screen.selectedModel?.providerId, screen.selectedModel?.model),
                    screen.selectedModel?.providerId,
                    screen.selectedModel?.model,
                    true,
                    { provider, model, reasoning ->
                        f.chat
                            .requestSessionModelSelection(
                                screen.openSessionId,
                                provider,
                                model,
                                reasoning,
                                screen.modelSelectionSnapshot,
                            ).await()
                            .also(onSaved)
                    },
                    reasoning = control.reasoning,
                    sessionKey = screen.openSessionId,
                )
            }
        }
    }

    private fun lunaTextResponseStream(): String =
        listOf(
            "response.output_item.added" to """{"output_index":0,"item":{"type":"message","id":"m1"}}""",
            "response.output_text.delta" to """{"output_index":0,"delta":"Fixture response"}""",
            "response.output_item.done" to
                """{"output_index":0,"item":{"type":"message","id":"m1","status":"completed"}}""",
            "response.completed" to
                """{"response":{"status":"completed","usage":{"input_tokens":1,"output_tokens":1}}}""",
        ).joinToString("") { (event, data) -> "event: $event\ndata: $data\n\n" }

    private class Fixture(
        val bindDirectory: (String) -> String = { it },
    ) : AutoCloseable {
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val name = "picker-${UUID.randomUUID()}.db"
        private val root = File(context.cacheDir, name).apply { mkdirs() }
        val storage = HelixStorage.open(context, name, File(root, "content"))
        val preferences = InMemoryLineStore()
        val wire = ScriptedSseWire()
        private val job = SupervisorJob()
        private val scope = CoroutineScope(job + Dispatchers.IO)
        private val status = ProviderTestStatusStore(preferences) { "model-picker-fixture" }
        val providers: ProviderService
        val chat: ChatService

        init {
            BuiltInModelRegistration.ensureRegistered(storage)
            status.builtInCatalog.save(
                BuiltInModelCatalog(
                    System.currentTimeMillis(),
                    listOf(BuiltInModel.MODEL_ID, "future"),
                    purposes =
                        listOf(BuiltInModel.MODEL_ID, "future").associateWith {
                            setOf(com.helix.provider.api.ModelPurpose.CHAT)
                        },
                ),
            )
            providers =
                ProviderService(
                    storage,
                    ProviderFactory(
                        { error("No credentials") },
                        wire.wireClient,
                        { error("No images") },
                        builtInWire = catalogAndGenerationWire(),
                    ),
                    status,
                    idGenerator = { UUID.randomUUID().toString() },
                    scope = scope,
                )
            storage.sessions.create(
                "saved",
                "Fixture",
                BuiltInModel.PROVIDER_ID,
                "future",
                System.currentTimeMillis(),
            )
            val staging =
                AttachmentStagingSupport(
                    AttachmentImporter(
                        SafImportPipeline(
                            ScopeRootResolver { root.toPath() },
                            SafSourceOpener { error("No attachments") },
                        ),
                    ),
                    "fixture",
                    { error("No attachments") },
                    { root.toPath().resolve(it.relativePath) },
                )
            chat =
                ConversationComposition(
                    storage,
                    providers,
                    ChannelSafetyProfileStore(com.helix.core.model.SafetyProfile.STANDARD),
                    conversationLaunchStore = LineConversationLaunchStore(preferences),
                    toolPipeline = (context.applicationContext as HelixApplication).appContainer.toolPipeline,
                    idGenerator = { UUID.randomUUID().toString() },
                    scope = scope,
                    attachmentStaging = staging,
                    bindSessionDirectory = bindDirectory,
                ).also { it.start() }.chatService
            providers.refresh()
        }

        /** Catalog discovery has its own response; it must never consume a generation SSE script. */
        private fun catalogAndGenerationWire() =
            object : WireClient {
                override suspend fun open(request: WireRequest): WireResponse =
                    if (request.url == BuiltInModel.CATALOG_URL) {
                        val entries =
                            listOf(BuiltInModel.MODEL_ID, "future").joinToString(",") {
                                """{"id":"$it","architecture":{"output_modalities":["text"]}}"""
                            }
                        WireResponse(
                            200,
                            mapOf("content-type" to listOf("application/json")),
                            SseBody("""{"data":[$entries]}""".toByteArray()),
                        )
                    } else {
                        wire.wireClient.open(request)
                    }
            }

        suspend fun ready() {
            withTimeout(10_000) {
                providers.rows.first { rows ->
                    rows.any {
                        it.id == BuiltInModel.PROVIDER_ID &&
                            it.modelSelectable(BuiltInModel.MODEL_ID)
                    }
                }
            }
        }

        suspend fun open() {
            ready()
            val session = storage.sessions.resolve("saved")
            val persisted =
                storage.sessionRunControls.forSession("saved")?.let {
                    RunControlConfig(
                        mode = it.mode,
                        chatToolsEnabled = it.chatToolsEnabled,
                        budgets = it.budgets,
                        reasoning = it.reasoning,
                        goalBudgets = it.goalBudgets,
                        immediateMessages = it.immediateMessages,
                    )
                }
            chat.openSession("saved")
            withTimeout(10_000) {
                combine(chat.screen, chat.runControl) { screen, control ->
                    screen.openSessionId == "saved" && screen.selectedModel?.providerId == session.providerId &&
                        screen.selectedModel?.model == session.modelId && (persisted == null || control == persisted)
                }.first { it }
            }
        }

        override fun close() {
            runBlocking<Unit> { job.cancelAndJoin() }
            storage.close()
            context.deleteDatabase(name)
            root.deleteRecursively()
        }
    }
}
