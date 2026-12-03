package com.hilex.app.chat

import com.helix.core.storage.repository.ToolCallOrigin
import com.helix.feature.conversation.application.ConversationHistoryRequest
import com.helix.feature.conversation.presentation.ChatScreenState
import com.helix.feature.conversation.presentation.ConversationEntry
import com.helix.feature.conversation.presentation.ToolTimelinePosition
import com.helix.feature.conversation.presentation.conversationScreenProjection
import com.hilex.app.R
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.infrastructure.conversation.RoomConversationHistoryReader
import com.hilex.app.provider.ProviderModelsIntegrationDeviceTest
import org.junit.Assert.assertEquals
import org.junit.Test
import com.helix.feature.conversation.R as ConversationR

class ChatTimelineOrderDeviceTest {
    @Test fun originalProtocolOrderSurvivesReverseToolRowInsertionAndProjectionReload() {
        ProviderModelsIntegrationDeviceTest.Fixture().use { f ->
            val storage = f.storage
            val batchSequence = prepareHistory(storage)
            val reader =
                RoomConversationHistoryReader(
                    storage,
                    f.service,
                    { _, _ -> "state" },
                    { ConversationR.string.tool_state_failed },
                )
            val projection = conversationScreenProjection { _, _ -> "state" }
            val state =
                ChatScreenState(
                    sessions = emptyList(),
                    openSessionId = "timeline",
                    messages = emptyList(),
                    toolTimeline = emptyList(),
                    selectedModel = null,
                    activeTurn = null,
                    pendingDisclosure = null,
                    blockedReason = null,
                    retryTargetTurnId = null,
                )
            repeat(2) {
                val snapshot = reader.read(ConversationHistoryRequest.capture("timeline", state, it.toLong()))
                val entry =
                    ConversationEntry(
                        "turn",
                        projection.messagesFor(snapshot),
                        projection.toolTimelineFor(snapshot, emptyList()),
                        emptyList(),
                    )
                assertEquals(
                    listOf("user", "before", "tool-4:turnfirst", "tool-4:turnsecond", "answer", "tool-4:turnmissing"),
                    entry.timeline.map { it.key },
                )
                assertEquals(null, entry.tools.last().position)
                assertEquals(
                    batchSequence,
                    entry.tools
                        .first()
                        .position
                        ?.sequence,
                )
            }
        }
    }

    @Test fun livePositionUsesBoundBatchBeyondRecentWindowAndRequiresVisibleOrigin() {
        ProviderModelsIntegrationDeviceTest.Fixture().use { f ->
            val storage = f.storage
            val reader = RoomConversationHistoryReader(storage, f.service, { _, _ -> "state" }, { R.string.app_name })
            storage.sessions.create("s", "Timeline", null, null, 1)

            fun batch(turn: String): Long {
                storage.turns.start(turn, "s", 1)
                val model = storage.modelCalls.append("model-$turn", turn, "{}", "COMPLETED")
                val message =
                    storage.messages.append(
                        "batch-$turn",
                        "s",
                        turn,
                        "ASSISTANT",
                        ChatHistoryBuilder.KIND_TOOL_CALLS,
                        """[{"id":"wire-a","localId":"a","name":"read","arguments":"{}"},""" +
                            """{"id":"wire-b","localId":"b","name":"read","arguments":"{}"}]""",
                    )
                for ((index, id) in listOf("a", "b").withIndex().reversed()) {
                    storage.toolCalls.append(
                        "$turn-$id",
                        turn,
                        id,
                        "read",
                        "1",
                        "{}",
                        "PENDING",
                        origin = ToolCallOrigin(model.id, index),
                    )
                }
                assertEquals(null, reader.positionForCall(turn, "a"))
                storage.modelCalls.bindToolMessage(model.id, message.id)
                return message.sequence
            }
            val first = batch("first")
            storage.withTransaction {
                repeat(256) { storage.messages.append("gap-$it", "s", null, "SYSTEM", "TEXT", "") }
            }
            val second = batch("second")
            storage.toolCalls.append("direct", "second", "direct", "read", "1", "{}", "PENDING")
            assertEquals(ToolTimelinePosition(first, 1), reader.positionForCall("first", "b"))
            assertEquals(ToolTimelinePosition(second, 0), reader.positionForCall("second", "a"))
            assertEquals(null, reader.positionForCall("second", "wire-a"))
            assertEquals(null, reader.positionForCall("second", "direct"))
            storage.messages.supersedeFrom("s", second, "edit")
            assertEquals(null, reader.positionForCall("second", "a"))
            assertEquals(ToolTimelinePosition(first, 0), reader.positionForCall("first", "a"))
        }
    }

    private fun prepareHistory(storage: com.helix.core.storage.HelixStorage): Long {
        storage.sessions.create("timeline", "Timeline", "p", "a", 1)
        storage.turns.start("turn", "timeline", 1)

        fun text(
            id: String,
            role: String,
            content: String,
        ) = storage.messages.append(id, "timeline", "turn", role, "TEXT", content)
        text("user", "USER", "Start")
        text("before", "ASSISTANT", "Checking")
        val batch =
            storage.messages.append(
                "batch",
                "timeline",
                "turn",
                "ASSISTANT",
                ChatHistoryBuilder.KIND_TOOL_CALLS,
                """[{"id":"wire-first","localId":"first","name":"read","arguments":"{}"},""" +
                    """{"id":"wire-second","localId":"second","name":"read","arguments":"{}"},""" +
                    """{"id":"missing","name":"read","arguments":"{}"}]""",
            )
        val missing =
            storage.messages.append(
                "missing",
                "timeline",
                "turn",
                "ASSISTANT",
                ChatHistoryBuilder.KIND_TOOL_CALLS,
                "[]",
            )
        storage.contentStore.delete(
            com.helix.core.storage.content.ContentRef
                .parse(requireNotNull(missing.contentRef)),
        )
        storage.messages.append(
            "malformed",
            "timeline",
            "turn",
            "ASSISTANT",
            ChatHistoryBuilder.KIND_TOOL_CALLS,
            "not JSON",
        )
        text("answer", "ASSISTANT", "Done")
        for (call in listOf("second", "first", "missing")) {
            storage.toolCalls.append(call, "turn", call, "read", "1", "{}", "COMPLETED")
        }
        return batch.sequence
    }
}
