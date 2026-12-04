package com.hilex.app.chat

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.ContextCompaction
import com.hilex.app.agent.TurnStartSpec
import com.hilex.app.infrastructure.agent.RoomTurnRoundStore
import com.hilex.app.infrastructure.agent.recoveryInspectionPromptIds
import com.hilex.app.infrastructure.conversation.RoomConversationHistoryReader
import com.hilex.core.agent.RecoveryInspectionIdentity
import com.hilex.core.model.ModelRole
import com.hilex.core.model.SystemClock
import com.hilex.core.storage.HelixStorage
import com.hilex.feature.conversation.application.ConversationHistoryRequest
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ToolTimelineRow
import com.hilex.feature.conversation.presentation.conversationScreenProjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class ChatScreenProjectionDeviceTest {
    @Test fun changingHistoryWindowDoesNotReintroduceCompletedLiveRows() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val name = "chat-window-${UUID.randomUUID()}.db"
        val files = File(app.filesDir, name)
        val storage = HelixStorage.open(app, name, files)
        try {
            storage.sessions.create("s", "Window", null, null, 1)
            storage.withTransaction {
                repeat(201) { i ->
                    storage.turns.start("t$i", "s", i.toLong())
                    storage.messages.append("m$i", "s", "t$i", "USER", "TEXT", "Message $i")
                    storage.toolCalls.append("local$i", "t$i", "same-wire", "read", "1", "{}", "COMPLETED")
                    storage.toolResults.append("r$i", "local$i", "COMPLETED", "result $i", null)
                    storage.turns.updateState(
                        storage.turns.resolve("t$i"),
                        com.hilex.core.model.TurnState.INTERRUPTED,
                        0,
                        i.toLong() + 1,
                        null,
                    )
                }
            }
            val reader =
                RoomConversationHistoryReader(storage, app.appContainer.providerService, { _, _ -> "unused" }, { 0 })
            val projection = conversationScreenProjection { _, _ -> "unused" }
            val latest = projection.toolTimelineFor(history(reader, "s"), emptyList())
            assertEquals((101..200).map { "t$it" }, latest.map { it.turnId })
            val full = projection.toolTimelineFor(history(reader, "s", latest, limit = 300), latest)
            assertEquals((0..200).map { "result $it" }, full.map { it.resultSummary })
            val older = projection.toolTimelineFor(history(reader, "s", full, limit = 1, through = 0), full)
            assertEquals(listOf("t0" to "same-wire"), older.map { it.turnId to it.callId })
            assertEquals(latest, projection.toolTimelineFor(history(reader, "s", older), older))
        } finally {
            storage.close()
            app.deleteDatabase(name)
            files.deleteRecursively()
        }
    }

    @Suppress("LongMethod") // One reopen round trip proves UI filtering and retained model protocol together.
    @Test
    fun toolProtocolStaysInModelHistoryButNeverBecomesAConversationBubbleAfterReopen() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val name = "chat-projection-${UUID.randomUUID()}.db"
        val files = File(app.filesDir, name)
        var storage = HelixStorage.open(app, name, files)
        try {
            storage.sessions.create("session", "Projection", null, null, 1)
            storage.turns.start("turn", "session", 2)
            storage.toolCalls.append("call", "turn", "call", "bash", "1", "{}", "FAILED", "Inspect file")
            storage.toolResults.append("result", "call", "FAILED", "fixture failure", null)
            val json = "{\"status\":\"SUCCEEDED\",\"result\":[1,2,3]}"
            val rows =
                listOf(
                    Triple("USER", ChatHistoryBuilder.KIND_TEXT, json),
                    Triple("ASSISTANT", ChatHistoryBuilder.KIND_TEXT, "```json\n$json\n```"),
                    Triple(
                        "ASSISTANT",
                        ChatHistoryBuilder.KIND_TOOL_CALLS,
                        "[{\"id\":\"call\",\"name\":\"code_javascript_run\",\"arguments\":\"{}\"}]",
                    ),
                    Triple(
                        "TOOL",
                        ChatHistoryBuilder.KIND_TOOL_RESULT,
                        """{"id":"call","tool":"code_javascript_run","status":"SUCCEEDED","summary":"output"}""",
                    ),
                    Triple("ASSISTANT", ContextCompaction.KIND, "internal summary"),
                    Triple("TOOL", ChatHistoryBuilder.KIND_TEXT, "legacy tool output"),
                    Triple("ASSISTANT", ChatHistoryBuilder.KIND_TEXT, ""),
                )
            rows.forEachIndexed { index, (role, kind, content) ->
                storage.messages.append("message-$index", "session", null, role, kind, content)
            }
            storage.close()
            storage = HelixStorage.open(app, name, files)
            val reader =
                RoomConversationHistoryReader(storage, app.appContainer.providerService, { _, _ -> "unused" }, { 0 })
            val projection = conversationScreenProjection { _, _ -> "unused" }
            val restored = projection.toolTimelineFor(history(reader, "session"), emptyList()).single()
            assertEquals("Inspect file", restored.modelIntent)
            assertEquals("{}", restored.requestSummary)
            assertEquals("fixture failure", restored.resultSummary)
            val live = listOf(restored.copy(durationMs = 400))
            val withDuration = projection.toolTimelineFor(history(reader, "session", live), live).single()
            assertEquals(400L, withDuration.durationMs)
            val visible = projection.messagesFor(history(reader, "session"))
            assertEquals(listOf("message-0", "message-1"), visible.map { it.id })
            assertEquals(listOf(json, "```json\n$json\n```"), visible.map { it.content })
            val persisted = storage.messages.listBySession("session")
            assertEquals(rows.size, persisted.size)
            val history =
                ChatHistoryBuilder.toModelMessagesStrict(
                    persisted.map {
                        ChatHistoryBuilder.PersistedRow(it.turnId, it.role, it.kind, storage.messages.readContent(it))
                    },
                )
            assertTrue(
                history.any {
                    it.toolCalls
                        .singleOrNull()
                        ?.id
                        ?.value == "call"
                },
            )
            assertTrue(history.any { it.role == ModelRole.TOOL && it.toolCallId?.value == "call" })
        } finally {
            storage.close()
            app.deleteDatabase(name)
            files.deleteRecursively()
        }
    }

    @Test fun recoveryOriginHidesOnlyTheInitialInspectionInputAfterReopen() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val name = "recovery-origin-${UUID.randomUUID()}.db"
        val files = File(app.filesDir, name)
        var storage = HelixStorage.open(app, name, files)
        try {
            seedInspectionHistory(storage)
            storage.close()
            storage = HelixStorage.open(app, name, files)
            val reader =
                RoomConversationHistoryReader(storage, app.appContainer.providerService, { _, _ -> "unused" }, { 0 })
            val rows = storage.messages.listBySession("s")
            val prompts = storage.recoveryInspectionPromptIds(rows)
            assertEquals(setOf("old-input", "new-input"), prompts)
            assertEquals("TEXT", storage.messages.resolve("old-input").kind)
            assertEquals(RecoveryInspectionIdentity.PROMPT_KIND, storage.messages.resolve("new-input").kind)
            val projection = conversationScreenProjection { _, _ -> "unused" }
            val snapshot = history(reader, "s")
            assertTrue(snapshot.messages.filter { it.presentation.id in prompts }.all { it.content == null })
            assertEquals(listOf("human", "steer", "reply"), projection.messagesFor(snapshot).map { it.id })
            assertEquals(listOf("reply"), projection.messagesFor(reader.messagesForTurn("new")).map { it.id })
            assertEquals("steer", storage.messages.latestUser("s")?.id)
            assertTrue(
                storage.sessionSearch
                    .search("private-observation")
                    .hits
                    .isEmpty(),
            )
            assertEquals("human", storage.sessionSearch.locateMessage("s", "same words", null, null)?.id)
        } finally {
            storage.close()
            app.deleteDatabase(name)
            files.deleteRecursively()
        }
    }

    private fun seedInspectionHistory(storage: HelixStorage) {
        storage.sessions.create("s", "History", null, null, 1)
        storage.turns.start("parent", "s", 1)
        storage.turns.start("original", "s", 2, "auto-recovery:other", recoveryFromTurnId = "parent")
        storage.messages.append("human", "s", "original", "USER", "TEXT", "same words")
        storage.turns.start(
            "old",
            "s",
            3,
            RecoveryInspectionIdentity.requestId("parent"),
            recoveryFromTurnId = "parent",
        )
        storage.messages.append("old-input", "s", "old", "USER", "TEXT", "same words private-observation")
        storage.messages.append("steer", "s", "old", "USER", "TEXT", "human steering")
        RoomTurnRoundStore.start(
            storage,
            SystemClock(),
            { "new-input" },
            TurnStartSpec(
                sessionId = "s",
                turnId = "new",
                firstModelCallId = "call",
                providerSnapshot = "provider",
                userText = "same words private-observation",
                clientRequestId = RecoveryInspectionIdentity.requestId("original"),
                recoveryFromTurnId = "original",
            ),
        )
        storage.messages.append("reply", "s", "new", "ASSISTANT", "TEXT", "recovery report")
    }

    private fun history(
        reader: RoomConversationHistoryReader,
        sessionId: String,
        live: List<ToolTimelineRow> = emptyList(),
        limit: Int = 100,
        through: Long = Long.MAX_VALUE,
    ) = reader.read(
        ConversationHistoryRequest.capture(
            sessionId,
            ChatScreenState(emptyList(), sessionId, null, emptyList(), live, null, null, null, null)
                .copy(historyLimit = limit, historyThrough = through),
            0,
        ),
    )
}
