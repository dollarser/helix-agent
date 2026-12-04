package com.hilex.app.agent

import com.hilex.core.model.ModelRole
import com.hilex.core.storage.entity.MessageEntity

/** Project durable execution history for the request without changing stored messages. */
internal object RecoveryContextPolicy {
    fun projectHistory(
        snapshot: ContextHistory.Snapshot,
        currentTurnId: String?,
        excludedProtocol: Set<String>,
        inspectionPromptIds: Set<String>,
        turnState: (String) -> String,
    ): ContextHistory.Snapshot {
        val rows =
            snapshot.rows.filterNot { row ->
                row.id in inspectionPromptIds && (currentTurnId == null || row.turnId != currentTurnId)
            }
        val contents = snapshot.contents.toMutableMap()
        val changes = mutableMapOf<String, MessageEntity?>()
        rows.groupBy { it.turnId }.forEach { (id, group) ->
            if (id == null || id == currentTurnId || id in excludedProtocol) return@forEach
            if (group.any { it.kind == ChatHistoryBuilder.KIND_TOOL_CALLS } && turnState(id) in stoppedStates) {
                projectStoppedBatches(group, contents, changes)
            }
        }
        return snapshot.copy(
            rows = rows.mapNotNull { if (it.id in changes) changes[it.id] else it },
            contents = contents,
        )
    }

    private val stoppedStates = setOf("INTERRUPTED", "NEEDS_REVIEW", "FAILED", "CANCELLED")

    /** Pair within each step, since a later response or another turn can reuse a provider call ID. */
    private fun projectStoppedBatches(
        rows: List<MessageEntity>,
        contents: MutableMap<String, String?>,
        changes: MutableMap<String, MessageEntity?>,
    ) {
        val results = mutableSetOf<Pair<String, String>>()
        for (row in rows.asReversed()) {
            val content = contents[row.id]
            when {
                row.kind == ChatHistoryBuilder.KIND_TOOL_RESULT && row.role == ModelRole.TOOL.name -> {
                    val message = ChatHistoryBuilder.toModelMessagesStrict(listOf(row.persisted(content))).single()
                    results.add(requireNotNull(message.toolCallId).value to requireNotNull(message.toolName).value)
                }

                row.kind == ChatHistoryBuilder.KIND_TOOL_CALLS && row.role == ModelRole.ASSISTANT.name -> {
                    val message = ChatHistoryBuilder.toModelMessagesStrict(listOf(row.persisted(content))).single()
                    val settled = message.toolCalls.map { (it.id.value to it.name.value) in results }
                    when {
                        settled.none { it } -> {
                            changes[row.id] =
                                row.copy(kind = ChatHistoryBuilder.KIND_TEXT).takeIf { message.text.isNotBlank() }
                            contents[row.id] = message.text
                        }

                        !settled.all { it } -> {
                            contents[row.id] =
                                AssistantToolResponseContent.retainCalls(requireNotNull(content), settled)
                        }
                    }
                    results.clear()
                }

                row.role == ModelRole.USER.name || row.kind == ChatHistoryBuilder.KIND_TEXT -> {
                    results.clear()
                }
            }
        }
    }

    private fun MessageEntity.persisted(content: String?) =
        ChatHistoryBuilder.PersistedRow(turnId, role, kind, content, id)

    fun modelHistoryRows(
        rows: List<ChatHistoryBuilder.PersistedRow>,
        predecessorTurnId: String?,
    ): List<ChatHistoryBuilder.PersistedRow> = rows.filter { row -> keep(row.turnId, row.role, predecessorTurnId) }

    fun keep(
        turnId: String?,
        role: String,
        predecessorTurnId: String?,
    ): Boolean =
        com.hilex.core.agent.RecoveryContextFilter
            .keep(turnId, role, predecessorTurnId)
}
