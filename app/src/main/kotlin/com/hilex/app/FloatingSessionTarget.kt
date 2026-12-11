package com.hilex.app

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

@Suppress("FunctionNaming", "FunctionName")
@androidx.compose.runtime.Composable
internal fun BindBackgroundConversation(
    container: AppContainer,
    navController: androidx.navigation.NavController,
    dialog: com.hilex.app.ui.MobileUseDialogState,
    drawer: androidx.compose.material3.DrawerState,
) {
    val activity = androidx.activity.compose.LocalActivity.current as? MainActivity
    androidx.compose.runtime.DisposableEffect(activity, navController, container, dialog, drawer) {
        activity?.backgroundConversationTarget = {
            val chat = container.chatService
            val screen = chat.screen.value
            val onConversation = navController.currentDestination?.route == ShellDestination.Sessions.route
            val visible = onConversation && dialog.request == null && !drawer.isOpen
            screen.openSessionId
                ?.takeIf { visible && screen.activeTurn != null && screen.isSending && chat.isCurrentConversation(it) }
                ?.let { FloatingSessionTarget(it, chat.navigationRevision.value) }
        }
        onDispose { activity?.backgroundConversationTarget = null }
    }
}
