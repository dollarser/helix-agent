package com.hilex.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.audit.runLog
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.test.parkFixtureForReview
import com.hilex.app.test.settleFixtureTerminal
import com.hilex.app.test.startFixtureTurn
import com.hilex.core.agent.ModelStreamTerminal
import com.hilex.core.agent.TurnMessageDraft
import com.hilex.core.agent.turn.TurnRoundCoordinator
import com.hilex.core.model.Clock
import com.hilex.core.model.ModelEvent
import com.hilex.core.model.ModelRole
import com.hilex.core.model.ToolCallId
import com.hilex.core.model.ToolCallState
import com.hilex.core.model.TurnState
import com.hilex.core.storage.HelixStorage
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.repository.MessageAttachmentRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

/** HXA-039 device fixture for current-call identity and transactional model-visible writes. */
@RunWith(AndroidJUnit4::class)
class TurnCoordinatorDeviceTest {
    @Test
    fun summaryPromptIdentityIsPersistedWithoutStoringPromptBody() {
        val storage = isolatedStorage()
        try {
            storage.sessions.create("summary-session", "Synthetic summary", null, null, 1000L)
            var nextId = 0
            val coordinator =
                startFixtureTurn(
                    storage,
                    FixedClock(2000L),
                    { "summary-generated-${nextId++}" },
                    TurnStartSpec("summary-session", "summary-turn", "summary-call", "snapshot", "hello"),
                )
            val prompt =
                com.hilex.core.agent
                    .PromptRegistry()
                    .register(
                        com.hilex.core.agent.PromptSection(
                            "context.compaction",
                            0,
                            com.hilex.core.agent.PromptScope.RUNTIME,
                            com.hilex.core.agent.PromptSource.BUILTIN_TEMPLATE,
                            verbatim = true,
                        ) { "Synthetic summary SYSTEM.\nHISTORY DATA:\n" },
                    ).resolveAndAssemble()
            kotlinx.coroutines.runBlocking { coordinator.recordPromptSnapshot(prompt, compacting = true) }
            val call = storage.modelCalls.resolve("summary-call")
            assertEquals(prompt.fingerprint, call.promptFingerprint)
            val metadata = requireNotNull(call.promptSections)
            assertTrue(metadata.contains("context.compaction"))
            assertTrue(!metadata.contains("Synthetic summary SYSTEM"))
            assertTrue(!metadata.contains("HISTORY DATA"))
        } finally {
            storage.close()
        }
    }

    @Test
    fun failedAtomicToolResponseCommitRollsBackRowsAndLeavesRoundOpen() {
        val storage = isolatedStorage()
        try {
            storage.sessions.create("rollback-session", "Synthetic rollback", null, null, 1000L)
            var failIds = false
            var nextId = 0
            val coordinator =
                startFixtureTurn(
                    storage,
                    FixedClock(2000L),
                    { if (failIds) "duplicate-message" else "rollback-id-${nextId++}" },
                    TurnStartSpec("rollback-session", "rollback-turn", "rollback-model", "snapshot", "hello"),
                )
            kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }.apply(
                ModelEvent.TextDelta("progress to preserve"),
            )
            kotlinx.coroutines.runBlocking { coordinator.beginToolBatch(listOf("call")) }
            failIds = true
            assertThrows(Exception::class.java) {
                kotlinx.coroutines.runBlocking {
                    coordinator.commitModelToolStep("""[{"id":"call","name":"time_now","arguments":"{}"}]""")
                }
            }
            assertTrue(!coordinator.snapshot().modelCallClosed)
            assertEquals("RUNNING", storage.modelCalls.resolve("rollback-model").state)
            assertEquals(
                listOf("hello"),
                storage.messages.listBySession("rollback-session").map(storage.messages::readContent),
            )
            failIds = false
            kotlinx.coroutines.runBlocking {
                coordinator.commitModelToolStep("""[{"id":"call","name":"time_now","arguments":"{}"}]""")
            }
            assertTrue(coordinator.snapshot().modelCallClosed)
            assertEquals("COMPLETED", storage.modelCalls.resolve("rollback-model").state)
        } finally {
            storage.close()
        }
    }

    @Test
    fun repositoryRejectsTurnStateBypass() {
        val storage = isolatedStorage()
        try {
            storage.sessions.create("session-1", "Transitions", null, null, 1_000L)
            val turn = storage.turns.start("turn-1", "session-1", 1_000L)

            assertThrows(IllegalArgumentException::class.java) {
                storage.turns.updateState(turn, TurnState.RUNNING_TOOL, 1, null, null)
            }
            assertEquals(TurnState.CREATED.name, storage.turns.resolve("turn-1").state)
        } finally {
            storage.close()
        }
    }

    @Test
    fun secondModelFailureTerminalizesSecondCallAndKeepsItsPartialText() {
        val storage = isolatedStorage()
        try {
            storage.sessions.create("session-1", "Coordinator", null, null, 1_000L)
            var nextId = 0
            val coordinator =
                startFixtureTurn(
                    storage,
                    FixedClock(2_000L),
                    { "generated-${nextId++}" },
                    TurnStartSpec("session-1", "turn-1", "model-1", "snapshot", "hello"),
                )

            val first = kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
            first.apply(ModelEvent.TextDelta("checking the time"))
            first.apply(ModelEvent.ToolCallStarted(0, ToolCallId("tool-1"), "time_now"))
            first.apply(ModelEvent.ToolArgumentsDelta(0, "{}"))
            first.apply(ModelEvent.ToolCallFinished(0))
            kotlinx.coroutines.runBlocking { coordinator.beginToolBatch(listOf("tool-1")) }
            kotlinx.coroutines.runBlocking {
                coordinator.commitModelToolStep("""[{"id":"tool-1","name":"time_now","arguments":"{}"}]""")
            }
            coordinator.settleBatchCall("tool-1", sideEffectUnknown = false)
            kotlinx.coroutines.runBlocking {
                coordinator.openNextModelCall(
                    listOf(TurnMessageDraft(ModelRole.TOOL, ChatHistoryBuilder.KIND_TOOL_RESULT, TOOL_RESULT)),
                    "model-2",
                )
            }

            val second = kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
            second.apply(ModelEvent.TextDelta("partial-second"))
            coordinator.settleFixtureTerminal(ModelStreamTerminal(TurnState.FAILED, "INTERNAL"))

            assertEquals(TurnState.FAILED.name, storage.turns.resolve("turn-1").state)
            assertEquals("COMPLETED", storage.modelCalls.resolve("model-1").state)
            assertEquals("FAILED", storage.modelCalls.resolve("model-2").state)
            val modelCalls = storage.modelCalls.listByTurn("turn-1")
            assertEquals(listOf(0L, 1L), modelCalls.map { it.ordinal })
            assertTrue(modelCalls.all { it.createdAt > 0 && it.settledAt != null })
            val toolMessage = storage.messages.resolve(requireNotNull(modelCalls.first().toolMessageId))
            assertEquals("turn-1", toolMessage.turnId)
            assertEquals(ChatHistoryBuilder.KIND_TOOL_CALLS, toolMessage.kind)
            val assistantTexts =
                storage.messages
                    .listBySession("session-1")
                    .filter { it.role == ModelRole.ASSISTANT.name && it.kind == ChatHistoryBuilder.KIND_TEXT }
                    .mapNotNull(storage.messages::readContent)
            assertEquals(listOf("partial-second"), assistantTexts)
            assertOriginalProgress(storage, requireNotNull(storage.messages.readContent(toolMessage)))
            assertTrue(
                storage.messages.listBySession("session-1").any { it.kind == ChatHistoryBuilder.KIND_TOOL_RESULT },
            )
        } finally {
            storage.close()
        }
    }

    @Test
    fun unknownSiblingParksTurnAndDoesNotOpenAnotherModelCall() = verifyUnknownSibling(cancelling = false)

    @Test
    fun unknownEffectWinsOverDurableCancellationWithoutReplay() = verifyUnknownSibling(cancelling = true)

    private fun assertOriginalProgress(
        storage: HelixStorage,
        toolResponse: String,
    ) {
        val progress =
            storage.messages.listBySession("session-1").single {
                it.role == ModelRole.ASSISTANT.name && it.kind == ChatHistoryBuilder.KIND_TOOL_PROGRESS
            }
        assertEquals("checking the time", storage.messages.readContent(progress))
        assertEquals(
            "checking the time",
            com.hilex.app.agent.AssistantToolResponseContent.text(
                kotlinx.serialization.json.Json.parseToJsonElement(
                    toolResponse,
                ) as kotlinx.serialization.json.JsonArray,
            ),
        )
    }

    private fun verifyUnknownSibling(cancelling: Boolean) {
        val storage = isolatedStorage()
        try {
            storage.sessions.create("session-review", "Review", null, null, 1_000L)
            var nextId = 0
            val coordinator =
                startFixtureTurn(
                    storage,
                    FixedClock(2_000L),
                    { "review-generated-${nextId++}" },
                    TurnStartSpec("session-review", "turn-review", "model-review-1", "snapshot", "do work"),
                )

            val stream = kotlinx.coroutines.runBlocking { coordinator.beginModelStream() }
            stream.apply(ModelEvent.ToolCallStarted(0, ToolCallId("call-ok"), "time_now"))
            stream.apply(ModelEvent.ToolArgumentsDelta(0, "{}"))
            stream.apply(ModelEvent.ToolCallFinished(0))
            stream.apply(ModelEvent.ToolCallStarted(1, ToolCallId("call-unknown"), "files.write"))
            stream.apply(ModelEvent.ToolArgumentsDelta(1, "{}"))
            stream.apply(ModelEvent.ToolCallFinished(1))
            kotlinx.coroutines.runBlocking { coordinator.beginToolBatch(listOf("call-ok", "call-unknown")) }
            val toolCallsJson =
                """[{"id":"call-ok","name":"time_now","arguments":"{}"},""" +
                    """{"id":"call-unknown","name":"files.write","arguments":"{}"}]"""
            kotlinx.coroutines.runBlocking { coordinator.commitModelToolStep(toolCallsJson) }
            seedSettledReviewBatch(storage)
            coordinator.settleBatchCall("call-ok", sideEffectUnknown = false)
            coordinator.settleBatchCall("call-unknown", sideEffectUnknown = true)

            if (cancelling) {
                val turn = storage.turns.resolve("turn-review")
                storage.turns.updateState(turn, TurnState.CANCELLING, turn.stepCount, null, null)
            }
            coordinator.parkFixtureForReview(listOf("call-unknown"))

            assertEquals(TurnState.NEEDS_REVIEW.name, storage.turns.resolve("turn-review").state)
            assertEquals(TurnState.NEEDS_REVIEW, coordinator.snapshot().phase)
            assertEquals(listOf("model-review-1"), storage.modelCalls.listByTurn("turn-review").map { it.id })
            assertEquals("COMPLETED", storage.modelCalls.resolve("model-review-1").state)
            assertEquals(ToolCallState.COMPLETED.name, storage.toolCalls.resolve("tc-ok").state)
            assertEquals("SUCCEEDED", storage.toolResults.byToolCall("tc-ok")?.status)
            assertEquals(ToolCallState.NEEDS_REVIEW.name, storage.toolCalls.resolve("tc-unknown").state)
            assertTrue(
                runLog(DiagnosticFilter(turnId = "turn-review", event = "turn.needs_review")).isNotEmpty(),
            )
        } finally {
            storage.close()
        }
    }

    @Test
    fun startBindsAttachmentsAtomicallyWithTheUserMessage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storage = isolatedStorage()
        try {
            val session = storage.sessions.create("session-attach", "Attach", null, null, 1_000L)
            val body = "attachment body\n"
            val file = File(context.cacheDir, "attach-${UUID.randomUUID()}.txt")
            file.writeText(body)
            val hash = FileContentStore.sha256Hex(body.toByteArray(Charsets.UTF_8))
            val artifact =
                storage.artifacts.register(
                    "artifact-attach-1",
                    session.id,
                    "input/attachments/att-1/note.txt",
                    "text/plain",
                    file.length(),
                    hash,
                    file,
                )
            var nextId = 0
            val coordinator =
                startFixtureTurn(
                    storage,
                    FixedClock(2_000L),
                    { "generated-${nextId++}" },
                    TurnStartSpec(
                        "session-attach",
                        "turn-attach-1",
                        "model-attach-1",
                        "snapshot",
                        "please read this",
                        attachments =
                            listOf(MessageAttachmentRepository.Binding(artifact.id, "REFERENCE", hash)),
                    ),
                )

            val userMessages =
                storage.messages
                    .listBySession("session-attach")
                    .filter { it.role == ModelRole.USER.name }
            assertEquals(1, userMessages.size)
            val bound = storage.messageAttachments.listByMessage(userMessages.first().id)
            assertEquals(1, bound.size)
            assertEquals(0, bound[0].ordinal)
            assertEquals(artifact.id, bound[0].artifactId)
            assertEquals("REFERENCE", bound[0].purpose)
            assertEquals(hash, bound[0].boundSha256)
            // The bind did not disturb the turn flow: it is waiting on the model.
            assertEquals(TurnState.WAITING_MODEL, coordinator.snapshot().phase)
        } finally {
            storage.close()
        }
    }

    private fun seedSettledReviewBatch(storage: HelixStorage) {
        storage.toolCalls.append(
            "tc-ok",
            "turn-review",
            "call-ok",
            "time_now",
            "1",
            "{}",
            ToolCallState.COMPLETED.name,
        )
        storage.toolResults.append("result-ok", "tc-ok", "SUCCEEDED", "ok", null)
        storage.toolCalls.append(
            "tc-unknown",
            "turn-review",
            "call-unknown",
            "files.write",
            "1",
            "{}",
            ToolCallState.NEEDS_REVIEW.name,
        )
    }

    private fun isolatedStorage(): HelixStorage {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val suffix = UUID.randomUUID().toString()
        return HelixStorage.open(context, "turn-coordinator-$suffix.db", File(context.filesDir, "turn-$suffix"))
    }

    private companion object {
        const val TOOL_RESULT = """{"id":"tool-1","tool":"time_now","status":"SUCCEEDED","summary":"ok"}"""
    }
}

private class FixedClock(
    private val millis: Long,
) : Clock {
    override fun now(): Instant = Instant.ofEpochMilli(millis)
}
