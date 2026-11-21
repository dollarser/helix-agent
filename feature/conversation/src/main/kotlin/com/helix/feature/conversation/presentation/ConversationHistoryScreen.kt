package com.helix.feature.conversation.presentation

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalFocusManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.helix.feature.conversation.application.SessionDirectory
import com.helix.feature.conversation.application.SessionHistoryActions
import com.helix.feature.conversation.presentation.SessionRenameDialog

/** Secondary history/search surface. Opening a row returns to the primary Conversation route. */
@Composable
@Suppress("FunctionName", "LongParameterList")
fun ConversationHistoryScreen(
    directory: SessionDirectory,
    actions: SessionHistoryActions,
    focusSearch: Boolean,
    onOpenConversation: (String) -> Unit,
    onNewConversation: () -> Unit,
    includesSession: (String) -> Boolean,
    sections: LazyListScope.() -> Unit,
    rowActions: @Composable (id: String, dismiss: () -> Unit) -> Unit,
    projectMatches: (String) -> Boolean,
    searchProjects: LazyListScope.(String) -> Unit,
    hitContext: @Composable (String) -> Unit,
    searchAction: @Composable () -> Unit = {},
) {
    val sessions by directory.sessions.collectAsStateWithLifecycle()
    val search by directory.search.collectAsStateWithLifecycle()
    val readFailed by directory.readFailed.collectAsStateWithLifecycle()
    var renameId by remember { mutableStateOf<String?>(null) }

    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(directory) {
        if (directory.search.value.query != query) directory.search(query)
        directory.refresh()
    }

    val focusManager = LocalFocusManager.current
    SessionListSection(
        sessions = sessions.filter { includesSession(it.id) },
        sections = sections,
        rowActions = rowActions,
        searchAction = searchAction,
        hitContext = hitContext,
        search = if (search.query == query) search else SessionSearchUiState(query = query, loading = true),
        projectMatches = projectMatches(query),
        searchProjects = searchProjects,
        readFailed = readFailed,
        onRetryRead = directory::refresh,
        onNew = onNewConversation,
        onOpen = { id ->
            focusManager.clearFocus()
            onOpenConversation(id)
        },
        onArchive = actions.archive,
        onRestore = actions.restore,
        onTasks = {},
        onRename = { renameId = it },
        onNavigation = {},
        onSearch = {
            query = it.takeUnless(String::isBlank).orEmpty()
            directory.search(query)
        },
        showHeader = false,
        focusSearch = focusSearch,
    )

    renameId?.let { id ->
        SessionRenameDialog(
            sessions.firstOrNull { it.id == id }?.title.orEmpty(),
            onDismiss = { renameId = null },
            onSave = {
                actions.rename(id, it)
                renameId = null
            },
        )
    }
}
