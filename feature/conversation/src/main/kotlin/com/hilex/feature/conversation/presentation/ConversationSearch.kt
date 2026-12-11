package com.hilex.feature.conversation.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class SearchMatch(
    val targetId: String,
    val listIndex: Int,
    val snippet: String,
    val messageSequence: Long? = null,
)

class ConversationSearchController {
    var query by mutableStateOf("")
        private set

    var matches by mutableStateOf<List<SearchMatch>>(emptyList())
        private set

    var currentMatchIndex by mutableIntStateOf(0)
        private set

    private var searchedProjection: ConversationTimelineProjection? = null
    private var searchedQuery = ""

    val currentMatch: SearchMatch?
        get() =
            if (matches.isNotEmpty() && currentMatchIndex in matches.indices) {
                matches[currentMatchIndex]
            } else {
                null
            }

    fun onQueryChange(
        newQuery: String,
        projection: ConversationTimelineProjection,
    ) {
        query = newQuery
        updateMatches(projection)
    }

    fun updateMatches(projection: ConversationTimelineProjection) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            resetMatches()
            return
        }
        if (searchedProjection === projection && searchedQuery == trimmed) return
        val found = findMatches(trimmed, projection)
        matches = found
        searchedProjection = projection
        searchedQuery = trimmed
        if (currentMatchIndex >= found.size) {
            currentMatchIndex = if (found.isNotEmpty()) found.size - 1 else 0
        }
    }

    fun nextMatch(): SearchMatch? {
        if (matches.isEmpty()) return null
        currentMatchIndex = (currentMatchIndex + 1) % matches.size
        return matches[currentMatchIndex]
    }

    fun prevMatch(): SearchMatch? {
        if (matches.isEmpty()) return null
        currentMatchIndex = if (currentMatchIndex - 1 < 0) matches.size - 1 else currentMatchIndex - 1
        return matches[currentMatchIndex]
    }

    fun selectTarget(id: String): SearchMatch? {
        val index = matches.indexOfFirst { it.targetId == id }
        if (index < 0) return null
        currentMatchIndex = index
        return currentMatch
    }

    fun clear() {
        query = ""
        resetMatches()
    }

    private fun resetMatches() {
        searchedProjection = null
        searchedQuery = ""
        matches = emptyList()
        currentMatchIndex = 0
    }
}

fun findMatches(
    query: String,
    projection: ConversationTimelineProjection,
): List<SearchMatch> =
    buildList {
        projection.rows.forEachIndexed { index, row ->
            when (row) {
                is ConversationRow.Content -> {
                    when (val content = row.content) {
                        is ConversationContent.Compacted -> {
                            Unit
                        }

                        is ConversationContent.Message -> {
                            val message = content.value
                            if (message.content.contains(query, ignoreCase = true)) {
                                add(SearchMatch(message.id, index, message.content, message.sequence))
                            }
                        }

                        is ConversationContent.Tool -> {
                            addToolMatch(content.value, query, index)
                        }

                        is ConversationContent.ToolGroup -> {
                            content.values.forEach { addToolMatch(it, query, index) }
                        }
                    }
                }

                is ConversationRow.Progress -> {
                    val text = row.turn.streamingText
                    if (!row.turn.state.isTerminal && !text.isNullOrBlank() &&
                        text.contains(query, ignoreCase = true)
                    ) {
                        add(SearchMatch(row.key, index, text))
                    }
                }

                else -> {
                    Unit
                }
            }
        }
    }

private fun MutableList<SearchMatch>.addToolMatch(
    tool: ToolTimelineRow,
    query: String,
    index: Int,
) {
    val arguments = presentToolPayload(tool.toolName, tool.requestSummary).text
    val result = tool.resultSummary?.let { presentToolPayload(tool.toolName, it).text }
    if (tool.toolName.contains(query, ignoreCase = true) || arguments.contains(query, ignoreCase = true) ||
        result?.contains(query, ignoreCase = true) == true
    ) {
        add(SearchMatch(tool.timelineKey, index, result?.takeIf(String::isNotEmpty) ?: arguments))
    }
}
