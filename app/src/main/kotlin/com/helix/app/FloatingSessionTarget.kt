package com.helix.app

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

internal data class FloatingSessionTarget(
    val session: String,
    val revision: Long,
) {
    fun matches(
        currentRevision: Long,
        screenSession: String?,
    ): Boolean = currentRevision == revision && screenSession == session

    suspend fun awaitScreen(
        navigation: StateFlow<Long>,
        screenSessions: Flow<String?>,
    ): Boolean {
        val (current, visible) =
            navigation.combine(screenSessions, ::Pair).first { (current, visible) ->
                current != revision || visible == session
            }
        return matches(current, visible)
    }
}
