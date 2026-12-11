package com.hilex.app.knowledge

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.TurnState
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.provider.api.wire.OkHttpWireClient
import com.hilex.provider.api.wire.WireClient
import com.hilex.provider.api.wire.WireRequest
import com.hilex.provider.api.wire.WireResponse
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

/** Opt-in synthetic-only real account acceptance with a bounded generation budget. */
class KnowledgeLiveModelDeviceTest {
    @Test
    fun liveSyntheticConversationReferencesAndSave(): Unit =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            val flag = args.getString("helix.knowledgeLiveModel")
            org.junit.Assume.assumeTrue("Explicit real-model opt-in is absent", flag != null)
            require(flag == "true")
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as HelixApplication
            val existingAccount = args.getString("helix.existingAccount") == "true"
            require(
                app.packageName.endsWith(".asrvalidation") ||
                    (existingAccount && app.packageName == "com.hilex.agent.pro"),
            )
            val providers = app.awaitAppContainer().providerService
            val factory =
                providers.javaClass
                    .getDeclaredField("factory")
                    .apply { isAccessible = true }
                    .get(providers)
            val field = factory.javaClass.getDeclaredField("builtInWire").apply { isAccessible = true }
            val original = field.get(factory) as WireClient
            require(original is com.hilex.app.account.BuiltInAccountWire)
            try {
                if (existingAccount) {
                    app.account.restore()
                    check(app.account.signedIn.value) { "Existing account is not signed in" }
                } else {
                    login(app, args.getString("accountCredentialBridge"))
                }
                // Match production: bind an invocation to the account after login.
                val observer = KnowledgeLiveWire(original.newInvocation())
                field.set(factory, observer)
                providers.builtInModels.refresh(true)
                val catalog = providers.builtInModels.current()
                File(app.cacheDir, "knowledge-live-preparation.json").writeText(
                    buildJsonObject {
                        put("loginPassed", app.account.signedIn.value)
                        put("catalogFailure", catalog.failure?.name ?: "none")
                        put("expectedModelListed", BuiltInModel.MODEL_ID in catalog.models)
                    }.toString(),
                )
                assertEquals("Built-in catalog fetch must succeed", null, catalog.failure)
                assertTrue("Expected model must be in gateway catalog", BuiltInModel.MODEL_ID in catalog.models)
                withTimeout(30_000) {
                    providers.rows.first { rows ->
                        rows.any { it.id == BuiltInModel.PROVIDER_ID && it.modelSelectable(BuiltInModel.MODEL_ID) }
                    }
                }
                if (args.getString("helix.renameOnly") == "true") {
                    verifyLiveNoteRename(app) { title -> observer.watchTitle(title) }
                } else if (args.getString("helix.sessionReferenceOnly") == "true") {
                    verifySessionReference(app, observer)
                } else if (args.getString("helix.distillOnly") == "true") {
                    verifyDistillation(app, observer)
                } else {
                    verifyConversation(app, observer)
                }
            } finally {
                field.set(factory, original)
                if (!existingAccount) withContext(NonCancellable) { app.account.logout() }
            }
        }

    @Suppress("LongMethod") // One real source-selected submission, its cancellation and exact saved reply.
    private suspend fun verifyDistillation(app: HelixApplication, wire: KnowledgeLiveWire) {
        val container = app.awaitAppContainer()
        val chat = container.chatService
        val library = app.knowledge
        val marker = UUID.randomUUID().toString()
        val text = "Synthetic Harbor budget is 137 tokens. Owner TEAM_SYNTH_42. No release date is given. $marker"
        val share =
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Synthetic Harbor material")
                .putExtra(Intent.EXTRA_TEXT, text)
        library.capture(share, "fixture").join()
        val source =
            withTimeout(10000) { library.items.first { rows -> rows.any { it.rawText == text } } }.single {
                it.rawText ==
                    text
            }
        val selected = library.references.select("SOURCE", source.id)
        val base = chat.createSession("Synthetic distillation", BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
        val sessions = mutableSetOf(base)
        var savedId: String? = null
        try {
            chat.openSession(base)
            withTimeout(10000) { chat.screen.first { it.openSessionId == base } }

            suspend fun begin(): ChatSubmission {
                assertTrue(startKnowledgeDistillation(app, chat, selected, { true }) {})
                val request = requireNotNull(chat.screen.value.disclosureSubmission)
                assertEquals(listOf(selected), request.knowledgeReferences)
                assertTrue(request.sessionId != base && sessions.add(request.sessionId))
                assertTrue(
                    container.storage.turns
                        .listBySession(request.sessionId)
                        .isEmpty(),
                )
                return request
            }
            val cancelled = begin()
            chat.cancelSubmission(cancelled).await()
            assertEquals(0, wire.requests)
            val request = begin()
            val accepted = chat.confirmSubmission(request).await().outcome as ChatSubmissionOutcome.Accepted
            withTimeout(90_000) {
                while (!TurnState
                        .valueOf(
                            container.storage.turns
                                .resolve(accepted.turnId)
                                .state,
                        ).isTerminal
                ) {
                    delay(50)
                }
            }
            val reply =
                container.storage.messages.byTurn(accepted.turnId).last {
                    it.role == "ASSISTANT" &&
                        it.kind == "TEXT"
                }
            val body = requireNotNull(container.storage.messages.readContent(reply))
            assertTrue(wire.metadataOnlyFirstRequest && wire.referencesSeen)
            assertTrue(body.contains("137") && body.contains("TEAM_SYNTH_42"))
            assertTrue(chat.saveDistilledReply(request.sessionId, reply.id).await())
            val saved =
                library.noteService.notes.value
                    .single { it.originMessageId == reply.id }
            savedId = saved.id
            assertEquals("KNOWLEDGE", saved.kind)
            assertEquals(body, saved.body)
            assertEquals(
                selected.sourceHash,
                com.hilex.core.storage.repository.KnowledgeOrigins
                    .decode(
                        saved.originReferencesJson,
                    ).single()
                    .sourceHash,
            )
        } finally {
            chat.closeSession()
            sessions.forEach { id ->
                container.storage.turns
                    .listBySession(id)
                    .forEach { chat.stopTurn(it.id) }
                container.storage.sessions.archive(id, System.currentTimeMillis())
            }
            savedId?.let { library.noteService.get(it)?.let { saved -> library.noteService.management.remove(saved) } }
            library.remove(source.id)
        }
    }

    @Suppress("LongMethod") // Two bounded real turns share an owned source and unconditional cleanup.
    private suspend fun verifySessionReference(app: HelixApplication, wire: KnowledgeLiveWire) {
        val c = app.awaitAppContainer()
        val chat = c.chatService
        val source = "synthetic-reference-${UUID.randomUUID()}"
        c.storage.sessions.create(source, "Synthetic Harbor transcript", null, null, System.currentTimeMillis())
        c.storage.messages.append(
            "message-$source",
            source,
            null,
            "USER",
            "TEXT",
            "Synthetic padding. ".repeat(900) + "Harbor transcript verification code is SYNTH_TAIL_7319.",
        )
        val target = chat.createSession("Synthetic reference answer", BuiltInModel.PROVIDER_ID, BuiltInModel.MODEL_ID)
        try {
            chat.openSession(target)
            chat.setMode(AgentMode.CHAT)
            chat.setChatToolsEnabled(true)
            delay(300)
            repeat(2) { index ->
                val request =
                    ChatSubmission(
                        target,
                        0,
                        UUID.randomUUID().toString(),
                        if (index == 0) {
                            "Search/read the attached transcript for its verification code. Return it exactly."
                        } else {
                            "Read the previously attached transcript again using session tools. " +
                                "Return its verification code."
                        },
                        referenceSourceSessionId = source.takeIf { index == 0 },
                        referenceKind =
                            com.hilex.core.model.input.ConversationReferenceKind.HISTORY
                                .takeIf { index == 0 },
                    )
                val outcome = chat.sendSubmission(request).await().outcome
                val accepted =
                    if (outcome is ChatSubmissionOutcome.PendingConfirmation) {
                        chat.confirmSubmission(request).await().outcome as ChatSubmissionOutcome.Accepted
                    } else {
                        outcome as ChatSubmissionOutcome.Accepted
                    }
                withTimeout(90_000) {
                    while (!TurnState
                            .valueOf(
                                c.storage.turns
                                    .resolve(accepted.turnId)
                                    .state,
                            ).isTerminal
                    ) {
                        delay(50)
                    }
                }
                assertEquals(
                    "COMPLETED",
                    c.storage.turns
                        .resolve(accepted.turnId)
                        .state,
                )
                assertTrue(
                    c.storage.toolCalls.listByTurn(accepted.turnId).any {
                        it.name == "session_search" || it.name == "session_read"
                    },
                )
                val answer =
                    c.storage.messages.byTurn(accepted.turnId).last {
                        it.role == "ASSISTANT" &&
                            it.kind == "TEXT"
                    }
                assertTrue(requireNotNull(c.storage.messages.readContent(answer)).contains("SYNTH_TAIL_7319"))
            }
            assertTrue(wire.conversationMetadataOnly)
            File(app.cacheDir, "conversation-live-facts.json").writeText(
                buildJsonObject {
                    put("realModel", true)
                    put("metadataOnlyFirstRequest", wire.conversationMetadataOnly)
                    put("longTailAndFollowupToolRead", true)
                    put("generationRequests", wire.requests)
                    put("model", BuiltInModel.MODEL_ID)
                }.toString(),
            )
        } finally {
            c.storage.turns
                .listBySession(target)
                .forEach { chat.stopTurn(it.id) }
            chat.closeSession()
            c.storage.sessions.archive(target, System.currentTimeMillis())
            c.storage.deleteSessionPermanently(source)
        }
    }

    private suspend fun login(
        app: HelixApplication,
        bridge: String?,
    ) {
        require(bridge == "http://127.0.0.1:19091/one-shot-credentials")
        val response =
            OkHttpWireClient(followRedirects = false, maxBodyBytes = 4096)
                .open(WireRequest("GET", bridge, emptyMap(), null))
        try {
            check(response.status == 200) { "Credential bridge unavailable" }
            val values = Json.parseToJsonElement(response.body.bytes().toString(Charsets.UTF_8)).jsonObject
            app.account.login(
                values.getValue("email").jsonPrimitive.content,
                values.getValue("password").jsonPrimitive.content,
            )
        } finally {
            response.body.close()
        }
    }

    @Suppress("LongMethod") // One real send with immutable history and saved-note assertions, then owned cleanup.
    private suspend fun verifyConversation(app: HelixApplication, wire: KnowledgeLiveWire) {
        val c = app.awaitAppContainer()
        val chat = c.chatService
        val library = app.knowledge
        val marker = UUID.randomUUID().toString()
        val previousAccess = library.agentAccess.enabled.value
        library.agentAccess.setEnabled(false)
        val session =
            chat.createSession(
                "Synthetic knowledge acceptance",
                BuiltInModel.PROVIDER_ID,
                BuiltInModel.MODEL_ID,
            )
        var sourceIds = emptyList<String>()
        var savedId: String? = null
        try {
            listOf(
                ("Synthetic padding. ".repeat(900) + "Synthetic Harbor budget is 137 tokens. $marker"),
                "Synthetic Harbor owner is TEAM_SYNTH_42. No release date is given. $marker",
            ).forEach { text ->
                library
                    .capture(
                        Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Synthetic Harbor source")
                            .putExtra(Intent.EXTRA_TEXT, text),
                        "synthetic fixture",
                    ).join()
            }
            val sources =
                withTimeout(10_000) {
                    library.items.first { items -> items.count { marker in it.rawText } == 2 }
                }.filter { marker in it.rawText }
            sourceIds = sources.map { it.id }
            val references = sourceIds.map { library.references.select("SOURCE", it) }
            chat.openSession(session)
            chat.setMode(AgentMode.CHAT)
            chat.setChatToolsEnabled(true)
            withTimeout(10_000) {
                while (c.storage.sessionRunControls
                        .forSession(session)
                        ?.mode != AgentMode.CHAT
                ) {
                    delay(50)
                }
            }
            val request =
                ChatSubmission(
                    session,
                    0,
                    UUID.randomUUID().toString(),
                    "Give Harbor budget, owner and release date. Preserve literal values. State missing facts.",
                    knowledgeReferences = references,
                )
            assertTrue(chat.sendSubmission(request).await().outcome is ChatSubmissionOutcome.PendingConfirmation)
            val accepted = chat.confirmSubmission(request).await().outcome as ChatSubmissionOutcome.Accepted
            withTimeout(90_000) {
                while (!TurnState
                        .valueOf(
                            c.storage.turns
                                .resolve(accepted.turnId)
                                .state,
                        ).isTerminal
                ) {
                    delay(50)
                }
            }
            assertEquals(
                "COMPLETED",
                c.storage.turns
                    .resolve(accepted.turnId)
                    .state,
            )
            val messages = c.storage.messages.byTurn(accepted.turnId)
            val answer = messages.last { it.role == "ASSISTANT" && it.kind == "TEXT" }
            val body = requireNotNull(c.storage.messages.readContent(answer))
            assertTrue("First request must carry metadata without source bodies", wire.metadataOnlyFirstRequest)
            assertTrue("Later requests must consume fetched tool evidence", wire.referencesSeen)
            assertTrue(body.contains("137") && body.contains("TEAM_SYNTH_42"))
            val user = messages.single { it.role == "USER" }
            val input = requireNotNull(c.storage.sessionInputs.forMessage(user.id))
            assertEquals(references, input.knowledgeReferences)
            val followup =
                ChatSubmission(
                    session,
                    0,
                    UUID.randomUUID().toString(),
                    "Read the attached Harbor source again with knowledge_read/search. " +
                        "Confirm its owner exactly; do not rely only on previous answer.",
                )
            val followupResult = chat.sendSubmission(followup).await().outcome
            val followupAccepted =
                if (followupResult is ChatSubmissionOutcome.PendingConfirmation) {
                    chat.confirmSubmission(followup).await().outcome as ChatSubmissionOutcome.Accepted
                } else {
                    followupResult as ChatSubmissionOutcome.Accepted
                }
            withTimeout(90_000) {
                while (!TurnState
                        .valueOf(
                            c.storage.turns
                                .resolve(followupAccepted.turnId)
                                .state,
                        ).isTerminal
                ) {
                    delay(50)
                }
            }
            assertEquals(
                "COMPLETED",
                c.storage.turns
                    .resolve(followupAccepted.turnId)
                    .state,
            )
            assertTrue(
                "Follow-up must really read the prior attached source",
                c.storage.toolCalls.listByTurn(followupAccepted.turnId).any {
                    it.name == "knowledge_read" ||
                        it.name == "knowledge_search"
                },
            )
            for (id in sourceIds.toList()) {
                library.remove(id)
                sourceIds = sourceIds - id
            }
            assertEquals(
                references,
                c.storage.sessionInputs
                    .forMessage(user.id)
                    ?.knowledgeReferences,
            )
            assertTrue(chat.saveReplyAsNote(session, answer.id).await())
            val note =
                library.noteService.notes
                    .first()
                    .single { it.originMessageId == answer.id }
            savedId = note.id
            assertEquals("NOTE", note.kind)
            assertEquals("DRAFT", note.state)
            assertEquals(body, note.body)
            assertEquals(
                references.map { it.resourceId },
                com.hilex.core.storage.repository.KnowledgeOrigins
                    .decode(
                        note.originReferencesJson,
                    ).map { it.resourceId },
            )
            assertEquals(
                2,
                c.storage.turns
                    .listBySession(session)
                    .size,
            )
            assertTrue(
                c.storage.toolCalls
                    .listByTurn(accepted.turnId)
                    .any { it.name == "knowledge_read" },
            )
            File(app.cacheDir, "knowledge-live-facts.json").writeText(
                buildJsonObject {
                    put("realModel", true)
                    put("metadataOnlyFirstRequest", wire.metadataOnlyFirstRequest)
                    put("fetchedEvidenceInLaterRequest", wire.referencesSeen)
                    put("answerValuesCorrect", true)
                    put("longTailBeyond12000", true)
                    put("followupReallyRetrieved", true)
                    put("globalAccessDisabled", true)
                    put("model", BuiltInModel.MODEL_ID)
                    put("referenceMetadataSurvivesSourceDeletion", true)
                    put("savedBodyAndReferencesExact", true)
                    put("generationRequests", wire.requests)
                }.toString(),
            )
            println("KNOWLEDGE_LIVE_ASSERTIONS_PASSED requests=${wire.requests}")
        } finally {
            library.agentAccess.setEnabled(previousAccess)
            c.storage.turns
                .listBySession(session)
                .forEach { chat.stopTurn(it.id) }
            chat.closeSession()
            savedId?.let { library.noteService.get(it)?.let { note -> library.noteService.management.remove(note) } }
            sourceIds.forEach { library.remove(it) }
            c.storage.sessions.archive(session, System.currentTimeMillis())
        }
    }
}

private class KnowledgeLiveWire(
    private val original: WireClient,
) : WireClient {
    var requests = 0
        private set
    var metadataOnlyFirstRequest = false
        private set
    var referencesSeen = false
        private set
    var conversationMetadataOnly = false
        private set

    private var observeTitle: ((String) -> Unit)? = null

    fun watchTitle(title: String): () -> Boolean {
        val seen = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        observeTitle = { body -> seen.add(title in body) }
        return { seen.firstOrNull() == false && seen.drop(1).any { it } }
    }

    override suspend fun open(request: WireRequest): WireResponse {
        if (request.method == "POST" && request.url == BuiltInModel.GENERATION_URL) {
            if (++requests > 10) throw IOException("Synthetic acceptance request budget exhausted")
            val body = requireNotNull(request.body).toString(Charsets.UTF_8)
            observeTitle?.invoke(body)
            if (requests == 1) {
                conversationMetadataOnly = body.contains("helix://conversation-reference/") &&
                    !body.contains("SYNTH_TAIL_7319")
                metadataOnlyFirstRequest = body.contains("referenceInputId") &&
                    !body.contains("137 tokens") && !body.contains("TEAM_SYNTH_42")
            }
            referencesSeen = referencesSeen || (
                body.contains("137 tokens") && body.contains("TEAM_SYNTH_42") &&
                    body.contains("No release date is given")
            )
        }
        return original.open(request)
    }
}
