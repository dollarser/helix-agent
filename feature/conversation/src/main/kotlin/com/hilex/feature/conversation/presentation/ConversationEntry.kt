package com.hilex.feature.conversation.presentation

import com.hilex.feature.conversation.presentation.SubscriptionRecoveryUi

/** Stable turn grouping; persisted messages keep their order inside each turn. */
data class ConversationEntry(
    val key: String,
    val messages: List<MessageUi>,
    val tools: List<ToolTimelineRow>,
    val recoveries: List<SubscriptionRecoveryUi>,
    val forkMessageId: String? = null,
    val compactions: List<ConversationContent.Compacted> = emptyList(),
) {
    val timeline: List<ConversationContent>
        get() =
            (
                messages.mapIndexed { index, message ->
                    ConversationContent.Message(message, message.sequence ?: index.toLong())
                } + tools.map { ConversationContent.Tool(it) } + compactions
            ).sortedWith(
                compareBy<ConversationContent> { it.sequence }.thenBy { it.index },
            )
}

fun conversationEntries(
    screen: ChatScreenState,
    turnsById: Map<String, TurnUi> = screen.turns.associateBy { it.id },
): List<ConversationEntry> {
    val keys = linkedSetOf<String>()
    // Inherited history has no live execution identity; it precedes newly executed Turns.
    screen.messages.takeWhile { it.turnId == null }.forEach { keys += "message-${it.id}" }
    keys += turnsById.keys
    keys += screen.replylessNotices.keys
    val compactions = screen.compactions.groupBy { it.turnId }
    keys += screen.historyEntryKeys()
    screen.toolTimeline.forEach { keys += it.turnId }
    screen.subscriptionRecoveries.forEach { keys += it.turnId }
    val messages = screen.messages.groupBy { it.turnId ?: "message-${it.id}" }
    val tools = CommandTitle.attachOriginalTitles(screen.toolTimeline).groupBy { it.turnId }
    val recoveries = screen.subscriptionRecoveries.groupBy { it.turnId }
    val inheritedIntermediate =
        screen.messages.indices.mapNotNullTo(mutableSetOf()) { index ->
            val message = screen.messages[index]
            message.id.takeIf { message.turnId == null && screen.messages.getOrNull(index + 1)?.role == "assistant" }
        }
    return keys.map { key ->
        val turnMessages = messages[key].orEmpty()
        val running = turnsById[key]?.state?.isTerminal == false || (screen.activeTurn?.id == key && screen.isSending)
        ConversationEntry(
            key,
            turnMessages,
            tools[key].orEmpty(),
            recoveries[key].orEmpty(),
            turnMessages
                .lastOrNull {
                    it.role == "assistant"
                }?.id
                ?.takeUnless { running || it in inheritedIntermediate },
            compactions[key].orEmpty(),
        )
    }
}

private fun ChatScreenState.historyEntryKeys(): List<String> {
    fun MessageUi.entryKey() = turnId ?: "message-$id"
    if (compactions.isEmpty()) return messages.map { it.entryKey() }
    val messageKeys = messages.map { (it.sequence ?: Long.MAX_VALUE) to it.entryKey() }
    val checkpointKeys = compactions.map { it.sequence to it.turnId }
    return (messageKeys + checkpointKeys).sortedBy { it.first }.map { it.second }
}

sealed interface ConversationContent {
    val sequence: Long
    val index: Int
    val key: String

    data class Compacted(
        override val key: String,
        val turnId: String,
        override val sequence: Long,
    ) : ConversationContent {
        override val index: Int get() = -1
    }

    data class Message(
        val value: MessageUi,
        override val sequence: Long,
    ) : ConversationContent {
        override val index: Int get() = -1
        override val key: String get() = value.id
    }

    data class ToolGroup(
        val values: List<ToolTimelineRow>,
    ) : ConversationContent {
        override val sequence: Long get() = requireNotNull(values.first().position).sequence
        override val index: Int get() = requireNotNull(values.first().position).index
        override val key: String get() = "group-${values.first().timelineKey}"
    }

    data class Tool(
        val value: ToolTimelineRow,
    ) : ConversationContent {
        override val sequence: Long get() = value.position?.sequence ?: Long.MAX_VALUE
        override val index: Int get() = value.position?.index ?: 0
        override val key: String get() = value.timelineKey
    }
}
