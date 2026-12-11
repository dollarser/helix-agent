package com.hilex.feature.conversation.presentation

/** Only group a continuous run before an answer in the current history window. */
internal fun processHistoryRows(
    entry: ConversationEntry,
    completed: Boolean,
    expandedProcesses: Set<String>,
): List<ConversationRow> =
    buildList {
        var seenTool = false
        val pending = mutableListOf<ConversationContent>()
        val answer = entry.lastVisibleAnswerSequence().takeIf { completed } ?: Long.MIN_VALUE

        fun appendContents(contents: List<ConversationContent>) {
            for (content in contents) {
                val tool = content.isToolRow()
                add(ConversationRow.Content(entry, content, tool && !seenTool))
                if (tool) seenTool = true
            }
        }

        fun flush() {
            if (pending.isEmpty()) return
            val messages = pending.count { it is ConversationContent.Message }
            if (messages == 0) {
                appendContents(groupCompletedTools(pending))
            } else {
                val first = pending.first().key
                val calls = pending.size - messages
                val expanded = "process-$first" in expandedProcesses
                add(ConversationRow.Process(first, entry.key, messages, calls, calls > 0 && !seenTool, expanded))
                if (calls > 0) seenTool = true
                if (expanded) appendContents(pending)
            }
            pending.clear()
        }

        for (content in entry.timeline) {
            val inProcess = content.sequence < answer
            if (content.isProcessCandidate(inProcess)) {
                pending += content
            } else {
                flush()
                appendContents(listOf(content))
            }
        }
        flush()
    }

private fun ConversationContent.isToolRow(): Boolean =
    this is ConversationContent.Tool || this is ConversationContent.ToolGroup

private fun ConversationEntry.lastVisibleAnswerSequence(): Long? =
    messages
        .filter { it.role == "assistant" && it.presentation == MessagePresentation.NORMAL && it.content.isNotBlank() }
        .mapNotNull { it.sequence }
        .maxOrNull()

private fun ConversationContent.isProcessCandidate(beforeAnswer: Boolean): Boolean =
    when (this) {
        is ConversationContent.Tool -> {
            value.canFoldInHistory()
        }

        is ConversationContent.Message -> {
            beforeAnswer && value.presentation == MessagePresentation.COMPLETED_PROGRESS &&
                value.isFoldableProgress()
        }

        is ConversationContent.Compacted, is ConversationContent.ToolGroup -> {
            false
        }
    }

internal fun MessageUi.isFoldableProgress(): Boolean =
    role == "assistant" && sequence != null &&
        presentation in setOf(MessagePresentation.COMPLETED_PROGRESS, MessagePresentation.PROGRESS) &&
        interruptionNotice == null &&
        images.isEmpty() && knowledgeReferences.isEmpty()
