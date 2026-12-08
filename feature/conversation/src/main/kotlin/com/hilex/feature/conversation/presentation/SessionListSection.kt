package com.hilex.feature.conversation.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.presentation.SessionRowUi
import com.hilex.feature.conversation.presentation.SessionSearchHitUi
import com.hilex.feature.conversation.presentation.SessionSearchUiState
import com.hilex.ui.shared.IndicatedLazyColumn
import com.hilex.ui.shared.NavigationMenuIcon
import com.hilex.ui.shared.UiLabels
import com.hilex.ui.shared.R as SharedR

// The Compose DSL keeps each section in one composable; detekt's LongMethod and
// CyclomaticComplexMethod do not model UI composition well (each item/branch is
// declarative layout, not control flow), so they are suppressed per composable
// (same convention as the app shell).
@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "LongParameterList")
internal fun SessionListSection(
    sessions: List<SessionRowUi>,
    search: SessionSearchUiState,
    onNew: () -> Unit,
    onOpen: (String) -> Unit,
    onArchive: (String) -> Unit,
    onRestore: (String) -> Unit,
    onTasks: () -> Unit,
    onRename: (String) -> Unit,
    onNavigation: () -> Unit,
    onModels: () -> Unit = {},
    onSearch: (String) -> Unit = {},
    needsProvider: Boolean = false,
    showHeader: Boolean = true,
    focusSearch: Boolean = false,
    rowsReady: Boolean = true,
    readFailed: Boolean = false,
    onRetryRead: () -> Unit = {},
    sessionProject: (String) -> String? = { null },
    sections: LazyListScope.(archivedOnly: Boolean, showSessions: (String) -> Unit) -> Unit = { _, _ -> },
    rowActions: @Composable (id: String, dismiss: () -> Unit) -> Unit = { _, _ -> },
    searchAction: @Composable () -> Unit = {},
    hitContext: @Composable (String) -> Unit = {},
    searchProjects: LazyListScope.(String, showSessions: (String) -> Unit) -> Unit = { _, _ -> },
    projectMatches: Boolean = false,
) {
    var archivedOnly by rememberSaveable { mutableStateOf(false) }
    val grouped =
        sessions.filter { search.isSearching || it.isArchived == archivedOnly }.groupBy {
            sessionProject(
                it.id,
            )
        }
    val visibleSessions = grouped[null].orEmpty()
    var searchExpanded by rememberSaveable(focusSearch) { mutableStateOf(focusSearch || showHeader) }
    var requestSearchFocus by rememberSaveable(focusSearch) { mutableStateOf(focusSearch) }
    val focusManager = LocalFocusManager.current
    BackHandler(archivedOnly && !search.isSearching) { archivedOnly = false }

    fun closeSearch() {
        focusManager.clearFocus()
        onSearch("")
        searchExpanded = false
    }
    BackHandler(searchExpanded && !showHeader) { closeSearch() }
    IndicatedLazyColumn(
        modifier = Modifier.fillMaxSize().padding(8.dp).testTag("chat-session-list"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        fun sessionRows(projectId: String?) {
            val rows = grouped[projectId].orEmpty()
            if (projectId != null && rows.isEmpty() && !readFailed) {
                item("project-empty:$projectId") {
                    Text(
                        stringResource(
                            if (archivedOnly &&
                                !search.isSearching
                            ) {
                                R.string.chat_empty_archive
                            } else {
                                R.string.chat_empty_sessions_hint
                            },
                        ),
                        Modifier.padding(start = 40.dp),
                    )
                }
            }
            items(rows, key = { "directory-session:${it.id}" }) { session ->
                DirectorySessionRow(session, projectId != null, onOpen) {
                    SessionRowMenu(session, onRename, onArchive, onRestore, rowActions)
                }
            }
        }
        if (showHeader) {
            item(key = "header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onNavigation, modifier = Modifier.testTag("open-navigation")) {
                        NavigationMenuIcon()
                    }
                    Text(
                        stringResource(if (archivedOnly) R.string.chat_archived_list else R.string.chat_session_header),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onTasks, modifier = Modifier.testTag("background-tasks-open")) {
                        Text(stringResource(R.string.background_tasks))
                    }
                    OutlinedButton(
                        onClick = onNew,
                        modifier = Modifier.testTag("chat-new-session"),
                    ) {
                        Text(stringResource(R.string.chat_new_session))
                    }
                }
            }
        }
        item(key = "search") {
            if (!searchExpanded) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) { searchAction() }
                    IconButton({
                        requestSearchFocus = true
                        searchExpanded = true
                    }, Modifier.testTag("chat-session-search-open")) {
                        Icon(
                            painterResource(SharedR.drawable.ic_files_search),
                            stringResource(R.string.chat_session_search_hint),
                        )
                    }
                }
            } else {
                val searchFocusRequester = remember { FocusRequester() }
                LaunchedEffect(requestSearchFocus) {
                    if (requestSearchFocus) {
                        searchFocusRequester.requestFocus()
                        requestSearchFocus = false
                    }
                }
                OutlinedTextField(
                    value = search.query,
                    onValueChange = onSearch,
                    placeholder = { Text(stringResource(R.string.chat_session_search_hint)) },
                    trailingIcon = {
                        if (search.isSearching) {
                            TextButton(
                                onClick = { onSearch("") },
                                modifier = Modifier.testTag("chat-session-search-clear"),
                            ) {
                                Text(stringResource(R.string.chat_session_search_clear))
                            }
                        } else if (!showHeader) {
                            TextButton(::closeSearch) { Text(stringResource(R.string.files_close)) }
                        }
                    },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocusRequester)
                            .testTag("chat-session-search-field"),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                )
            }
        }
        if (readFailed && !search.isSearching) {
            item(key = "directory-read-error") {
                Text(stringResource(com.hilex.ui.shared.R.string.local_list_read_failed))
                TextButton(onRetryRead) { Text(stringResource(com.hilex.ui.shared.R.string.chat_retry)) }
            }
        }
        if (!rowsReady) return@IndicatedLazyColumn
        if (search.isSearching) {
            searchProjects(search.query, ::sessionRows)
            if (search.loading) {
                item(key = "search-loading") {
                    LinearProgressIndicator(Modifier.fillMaxWidth().testTag("chat-session-search-loading"))
                }
            }
            if (search.failed) {
                item(key = "search-read-error") {
                    Text(stringResource(com.hilex.ui.shared.R.string.local_list_read_failed))
                    TextButton({ onSearch(search.query) }, Modifier.testTag("chat-session-search-retry")) {
                        Text(stringResource(com.hilex.ui.shared.R.string.chat_retry))
                    }
                }
            }
            if (search.truncated) {
                item(key = "search-scope") {
                    Text(
                        stringResource(R.string.chat_session_search_truncated),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("chat-session-search-scope"),
                    )
                }
            }
            val hasMatches = projectMatches || search.hits.isNotEmpty()
            if (!hasMatches && !search.failed && !search.loading) {
                item(key = "search-empty") {
                    Text(
                        stringResource(R.string.chat_session_search_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("chat-session-search-empty"),
                    )
                }
            } else {
                val activeHits = search.hits.filter { !it.isArchived }
                val archivedHits = search.hits.filter { it.isArchived }
                if (activeHits.isNotEmpty()) {
                    item(key = "search-group-active") {
                        Text(
                            stringResource(R.string.chat_session_search_group_active),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.testTag("chat-session-search-group-active"),
                        )
                    }
                    items(activeHits, key = { it.sessionId }) { hit -> SessionSearchHitRow(hit, onOpen, hitContext) }
                }
                if (archivedHits.isNotEmpty()) {
                    item(key = "search-group-archived") {
                        Text(
                            stringResource(R.string.chat_session_search_group_archived),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.testTag("chat-session-search-group_archived"),
                        )
                    }
                    items(archivedHits, key = { it.sessionId }) { hit -> SessionSearchHitRow(hit, onOpen, hitContext) }
                }
            }
        } else {
            sections(archivedOnly, ::sessionRows)
            if (needsProvider && !archivedOnly) {
                item(key = "provider-setup") {
                    OutlinedButton(onModels, Modifier.testTag("chat-setup-provider")) {
                        Text(stringResource(R.string.chat_setup_provider))
                    }
                }
            }
            item(key = "archive-navigation") {
                TextButton({ archivedOnly = !archivedOnly }, Modifier.testTag("chat-archive-list-toggle")) {
                    Text(stringResource(if (archivedOnly) R.string.chat_active_list else R.string.chat_archived_list))
                }
            }
            if (visibleSessions.isEmpty() && !readFailed) {
                item(key = "empty") {
                    Text(
                        stringResource(
                            if (archivedOnly) R.string.chat_empty_archive else R.string.chat_empty_sessions_hint,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            sessionRows(null)
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun DirectorySessionRow(
    session: SessionRowUi,
    nested: Boolean,
    onOpen: (String) -> Unit,
    menu: @Composable () -> Unit,
) {
    Surface(modifier = Modifier.padding(start = if (nested) 28.dp else 0.dp), shape = MaterialTheme.shapes.medium) {
        Row(
            modifier =
                Modifier
                    .testTag("chat-session-${session.id}")
                    .clickable { onOpen(session.id) }
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        session.title.ifBlank { stringResource(R.string.chat_new_session) },
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        UiLabels.formatTime(session.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                val noProvider = stringResource(R.string.chat_no_provider)
                val archivedSuffix = stringResource(R.string.chat_archived_suffix)
                Text(
                    buildString {
                        append(session.providerName ?: noProvider)
                        if (session.model != null) append(" · ${session.model}")
                        if (session.isArchived) append(archivedSuffix)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            menu()
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun SessionRowMenu(
    session: SessionRowUi,
    onRename: (String) -> Unit,
    onArchive: (String) -> Unit,
    onRestore: (String) -> Unit,
    rowActions: @Composable (String, () -> Unit) -> Unit,
) {
    var expanded by remember(session.id) { mutableStateOf(false) }
    val dismiss = { expanded = false }
    val title = session.title.ifBlank { stringResource(R.string.chat_new_session) }
    Box {
        IconButton({ expanded = true }, Modifier.testTag("chat-session-menu-${session.id}")) {
            Icon(
                painterResource(SharedR.drawable.ic_more_vertical),
                stringResource(R.string.chat_session_actions, title),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = dismiss) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_rename)) },
                onClick = {
                    dismiss()
                    onRename(session.id)
                },
            )
            rowActions(session.id, dismiss)
            DropdownMenuItem(
                text = {
                    Text(stringResource(if (session.isArchived) R.string.chat_restore else R.string.chat_archive))
                },
                modifier = Modifier.testTag(if (session.isArchived) "chat-restore" else "chat-archive"),
                onClick = {
                    dismiss()
                    if (session.isArchived) onRestore(session.id) else onArchive(session.id)
                },
            )
        }
    }
}

/** One bounded search hit (HXA-191 slice): title + archive suffix, and the snippet when a body matched. */
@Composable
@Suppress("FunctionName")
private fun SessionSearchHitRow(
    hit: SessionSearchHitUi,
    onOpen: (String) -> Unit,
    hitContext: @Composable (String) -> Unit,
) {
    Surface(shape = MaterialTheme.shapes.medium) {
        Column(
            modifier =
                Modifier
                    .testTag("chat-session-hit-${hit.sessionId}")
                    .clickable { onOpen(hit.sessionId) }
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                buildString {
                    append(hit.title.ifBlank { stringResource(R.string.chat_new_session) })
                    if (hit.isArchived) append(stringResource(R.string.chat_archived_suffix))
                },
                style = MaterialTheme.typography.titleSmall,
            )
            hitContext(hit.sessionId)
            hit.messageSnippet?.let { snippet ->
                Text(
                    snippet,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("chat-session-hit-snippet-${hit.sessionId}"),
                )
            }
        }
    }
}
