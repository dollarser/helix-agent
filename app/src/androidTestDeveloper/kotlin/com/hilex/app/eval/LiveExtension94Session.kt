package com.hilex.app.eval

import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.AppContainer
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.skills.SkillSource
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Full Access requires an exclusively owned disposable installation, including its shared storage. */
internal fun liveExtension94(block: suspend LiveExtension94Session.() -> Unit): Unit =
    runBlocking {
        val optIn = InstrumentationRegistry.getArguments().getString("helixExtension94SyntheticOnly")
        assumeTrue(optIn != null)
        require(optIn == "true")
        requireLiveEvaluation()
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val c = app.awaitAppContainer()
        app.runtimeRecoveryReady.await()
        requireEmptyFixture(app, c)
        val provider = builtInEvaluationProvider()
        val chat = c.chatService
        val previous = chat.screen.value.openSessionId
        val id = chat.createSession("Synthetic extension acceptance", provider, BuiltInModel.MODEL_ID)
        evidence94("session=$id")
        val fixture = LiveExtension94Session(app, c, id)
        try {
            c.sessionPermissionEdit.saveSessionConfig(
                id,
                SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                System.currentTimeMillis(),
            )
            check(c.sessionAccessService.load(id).isEmpty()) { "FIXTURE: unexpected cross-session access" }
            check(
                c.storage.turns
                    .listBySession(id)
                    .isEmpty(),
            )
            configureOwnedModelSession(c.storage, chat, id, AgentMode.ACT)
            fixture.delivery.observe()
            fixture.block()
        } finally {
            withContext(NonCancellable) {
                try {
                    stopOwnedCase(c.storage, chat, id)
                } finally {
                    try {
                        fixture.delivery.restore()
                        fixture.restore()
                    } finally {
                        if (previous == null) chat.closeSession() else chat.openSession(previous)
                    }
                }
            }
        }
    }

private suspend fun requireEmptyFixture(
    app: HelixApplication,
    c: AppContainer,
) {
    val library = app.knowledge
    library.recovery.join()
    library.noteService.recovery.join()
    library.refresh()
    check(
        !library.storageError.value && library.items.value.isEmpty() &&
            library.noteService.notes.value
                .isEmpty(),
    ) {
        "FIXTURE: knowledge store must be healthy and empty"
    }
    check(
        library.answerHistory.answers.value
            .isEmpty() && library.pendingSaves.value.isEmpty(),
    )
    check(
        c.chatService.screen.value.pendingAttachments
            .isEmpty(),
    )
    val root = File(app.filesDir, "memory").toPath()
    if (!Files.notExists(root)) {
        Files.walk(root).use { paths ->
            check(paths.allMatch { Files.isDirectory(it) && !Files.isSymbolicLink(it) }) {
                "FIXTURE: existing memory must stay offline"
            }
        }
    }
    check(
        c.storage.turns
            .listActive()
            .isEmpty(),
    )
    check(
        c.pluginService.list().all { it.native != null } &&
            c.storage.mcpServers
                .list()
                .isEmpty(),
    )
    check(c.skillRepository.list().all { it.key.source == SkillSource.BUILT_IN })
}

internal class LiveExtension94Session(
    val app: HelixApplication,
    val c: AppContainer,
    val id: String,
) {
    val delivery = Live94Delivery(c)
    val tag =
        UUID
            .randomUUID()
            .toString()
            .replace("-", "")
            .take(12)
    private val cleanup = mutableListOf<suspend () -> Unit>()
    val root by lazy {
        val binding = requireNotNull(c.storage.workspaces.binding(id))
        c.storage.workspaces
            .managedDirectory(binding.workspaceId)
            .resolve(binding.relativePath)
            .toFile()
    }

    fun onClose(action: suspend () -> Unit) {
        cleanup.add(action)
    }

    suspend fun restore() {
        val errors = cleanup.asReversed().mapNotNull { runCatching { it() }.exceptionOrNull() }
        if (errors.isNotEmpty()) {
            throw AssertionError("FIXTURE: restoration failed").apply {
                errors.forEach { addSuppressed(it) }
            }
        }
    }

    @Suppress("CyclomaticComplexMethod") // Check disclosure, durable calls and the provider binding separately.
    suspend fun ask(prompt: String): Extension94Turn {
        val storage = c.storage
        val chat = c.chatService
        check(storage.sessionPermissionConfigs.forSession(id)?.mode == SessionPermissionMode.FULL_ACCESS)
        val session = storage.sessions.resolve(id)
        check(session.providerId == BuiltInModel.PROVIDER_ID && session.modelId == BuiltInModel.MODEL_ID)
        withTimeout(15_000) {
            chat.screen.first { it.openSessionId == id && !it.isSending && !it.preparingDraft }
        }
        val request = ChatSubmission(id, 0, UUID.randomUUID().toString(), prompt)
        val first = chat.sendSubmission(request).await().outcome
        val outcome =
            if (first is ChatSubmissionOutcome.PendingConfirmation) {
                val disclosure = requireNotNull(chat.screen.value.pendingDisclosure)
                check(disclosure.providerId == BuiltInModel.PROVIDER_ID)
                check(disclosure.attachments.isEmpty() && !disclosure.hasHighSensitive)
                chat.confirmSubmission(request).await().outcome
            } else {
                first
            }
        check(outcome is ChatSubmissionOutcome.Accepted) { "FIXTURE: submission rejected" }
        val turn = awaitModelTurnOutcome(storage, outcome.turnId)
        val calls = storage.toolCalls.listByTurn(turn.id)
        val receipts =
            calls.mapNotNull { call ->
                if (call.state != "COMPLETED" || !call.name.startsWithAnyExtension()) return@mapNotNull null
                val result =
                    storage.toolResults.byToolCall(call.id)?.takeIf {
                        it.verified && it.status == "SUCCEEDED" && delivery.accepted("${turn.id}/${call.id}")
                    } ?: return@mapNotNull null
                val content = requireNotNull(storage.toolResults.readContent(result))
                Extension94Receipt(call.name, JSONObject(call.argsJson), JSONObject(content))
            }
        val events = events(calls)
        val verified = receipts.joinToString { it.name }
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString("stream", "EXT94 turn=${turn.id} ${turn.state} calls=[$events] verified=[$verified]\n")
            },
        )
        check(turn.state == "COMPLETED") { "Turn ${turn.state} ${turn.errorCode}" }
        val models = storage.modelCalls.listByTurn(turn.id)
        check(
            models.any { it.state == "COMPLETED" } &&
                models.all {
                    val target = JSONObject(it.providerSnapshot)
                    target.getString("providerId") == BuiltInModel.PROVIDER_ID &&
                        target.getString("model") == BuiltInModel.MODEL_ID
                },
        )
        val last = storage.messages.byTurn(turn.id).last { it.role == "ASSISTANT" && it.kind == "TEXT" }
        return Extension94Turn(receipts, requireNotNull(storage.messages.readContent(last)))
    }

    private fun events(calls: List<com.hilex.core.storage.entity.ToolCallEntity>) =
        calls.joinToString { call ->
            val detail =
                if (call.name == "skills_run" && call.state == "FAILED") {
                    val summary =
                        c.storage.toolResults
                            .byToolCall(call.id)
                            ?.summary
                            .orEmpty()
                    val category =
                        listOf("unavailable", "invalid", "denied", "missing", "timeout", "exit", "not found")
                            .firstOrNull { summary.contains(it, ignoreCase = true) } ?: "other"
                    ":started=${call.executionStarted}:$category"
                } else {
                    ""
                }
            "${call.name}=${call.state}$detail"
        }

    private fun String.startsWithAnyExtension() =
        substringBefore('_') in setOf("memory", "knowledge", "skills", "plugins")
}

internal data class Extension94Receipt(
    val name: String,
    val args: JSONObject,
    val output: JSONObject,
)

internal class Extension94Turn(
    private val receipts: List<Extension94Receipt>,
    val answer: String,
) {
    fun verify(
        name: String,
        matches: Extension94Receipt.() -> Boolean,
    ) {
        check(receipts.any { it.name == name && it.matches() }) { "Missing verified matching $name receipt" }
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply { putString("live94", "matched=$name") },
        )
    }
}

internal fun JSONObject.hasRow(
    key: String,
    matches: (JSONObject) -> Boolean,
): Boolean {
    val rows = optJSONArray(key) ?: return false
    return (0 until rows.length()).any { matches(rows.getJSONObject(it)) }
}
