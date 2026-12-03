package com.hilex.app.chat

import com.helix.core.storage.HelixStorage
import com.helix.feature.conversation.presentation.ToolTimelinePosition
import com.hilex.app.agent.ChatHistoryBuilder
import com.hilex.app.agent.ContextHistory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Display order comes from the existing persisted protocol, never wall-clock result arrival. */
internal object ChatTimelineOrder {
    fun positions(
        storage: HelixStorage,
        history: List<com.helix.core.storage.entity.MessageEntity>,
    ): Map<Pair<String, String>, ToolTimelinePosition> =
        history
            .filter { it.kind == ChatHistoryBuilder.KIND_TOOL_CALLS && it.role == "ASSISTANT" && it.turnId != null }
            .flatMap { row ->
                val content =
                    try {
                        ContextHistory.read(storage, row)
                    } catch (_: IllegalArgumentException) {
                        // Unreadable display history has no position; execution validation stays strict.
                        null
                    }
                val calls =
                    ChatHistoryBuilder
                        .toModelMessages(
                            listOf(
                                ChatHistoryBuilder.PersistedRow(
                                    row.turnId,
                                    row.role,
                                    row.kind,
                                    content,
                                    row.id,
                                ),
                            ),
                        ).flatMap { it.toolCalls }
                if (calls.isEmpty()) return@flatMap emptyList()
                val refs = Json.parseToJsonElement(requireNotNull(content)) as JsonArray
                calls.mapIndexedNotNull { index, _ ->
                    val localId =
                        ((refs[index] as? JsonObject)?.get("localId") as? JsonPrimitive)
                            ?.takeIf { it.isString }
                            ?.content
                            ?.takeIf { it.isNotBlank() } ?: return@mapIndexedNotNull null
                    val identity = requireNotNull(row.turnId) to localId
                    identity to ToolTimelinePosition(row.sequence, index)
                }
            }.toMap()
}
