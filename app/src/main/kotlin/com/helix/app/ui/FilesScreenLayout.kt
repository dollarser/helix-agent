package com.helix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.helix.app.R
import com.helix.ui.shared.IndicatedLazyColumn
import com.helix.ui.shared.indicatedHorizontalScroll
import com.helix.ui.shared.indicatedVerticalScroll
import com.helix.feature.conversation.R as ConversationR
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun FilesScreenLayout(
    state: FilesScreenState,
    actions: FilesScreenActions,
    onPermissions: (String) -> Unit,
    openTerminal: ((String) -> Unit)? = null,
) {
    when {
        state.recentOpen -> FilesRecent(state, actions)
        state.workspacesOpen -> FilesWorkspaces(state)
        state.homeOpen -> FilesHome(state, actions, onPermissions)
        else -> FilesDirectoryLayout(state, actions, openTerminal)
    }
}

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod")
private fun FilesDirectoryLayout(
    state: FilesScreenState,
    actions: FilesScreenActions,
    openTerminal: ((String) -> Unit)?,
) {
    with(actions) {
        with(state) {
            val visible = entries
            val searching = searchQuery.isNotBlank()
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp).testTag("screen-files"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilesLocationBar(state, actions)
                val terminalSource =
                    selectedScopeId == "app" || selectedScopeId.startsWith("af-") ||
                        com.helix.app.files.SharedStorageAccess
                            .isScope(selectedScopeId) ||
                        sources.any { it.scopeId == selectedScopeId && it.workspaceBackend == "PATH" }
                if (terminalSource && !trashOpen && openTerminal != null) {
                    TextButton(onClick = {
                        openTerminal("scope:$selectedScopeId:${currentPath.ifBlank { "." }}")
                    }, modifier = Modifier.testTag("files-open-terminal")) {
                        Text(str(R.string.terminal_open))
                    }
                }

                // 长操作进度/取消 + 状态 + 部分失败清单.
                if (batchBusy) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            batchLabel ?: str(R.string.files_batch_in_progress),
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.testTag("files-batch-progress"),
                        )
                        TextButton(
                            onClick = { cancelFlag.set(true) },
                            modifier = Modifier.testTag("files-batch-cancel"),
                        ) {
                            Text(str(SharedR.string.common_cancel))
                        }
                    }
                }
                status?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("files-status"))
                }
                batchDestination
                    ?.takeIf { target -> sources.any { it.scopeId == target.scopeId && it.available } }
                    ?.let { target ->
                        TextButton(
                            onClick = {
                                status = null
                                batchFailures = emptyList()
                                openLocation(target.scopeId, target.relativePath)
                            },
                            modifier = Modifier.testTag("files-batch-open-destination"),
                        ) { Text(str(R.string.files_dest_open)) }
                    }
                if (batchFailures.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.testTag("files-failure-list"),
                    ) {
                        batchFailures.take(MAX_FAILURE_DETAIL_LINES).forEach { item ->
                            val detail = item.detail.ifBlank { "-" }
                            Text(
                                "· ${item.sourceRelativePath} — ${str(item.outcomeLabel())}：$detail",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (batchFailures.size > MAX_FAILURE_DETAIL_LINES) {
                            Text(
                                str(R.string.files_items_overflow, batchFailures.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (listingTruncated && !trashOpen) {
                    Text(
                        str(if (searching) R.string.files_search_partial else R.string.files_listing_partial),
                        modifier = Modifier.testTag("files-listing-partial"),
                    )
                }
                HorizontalDivider()

                // Body: the trash panel, or the directory listing (list / grid).
                Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    if (trashOpen) {
                        Column(
                            modifier = Modifier.fillMaxSize().indicatedVerticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(str(R.string.files_trash_title), style = MaterialTheme.typography.titleMedium)
                                TextButton(
                                    onClick = { state.goBack() },
                                    modifier = Modifier.testTag("files-trash-back"),
                                ) {
                                    Text(str(R.string.files_back))
                                }
                                if (canMutate) {
                                    TextButton(
                                        onClick = { requestTrashDeletion() },
                                        enabled = trashEntries.isNotEmpty(),
                                        modifier = Modifier.testTag("files-trash-empty"),
                                    ) {
                                        Text(str(R.string.files_empty_trash))
                                    }
                                }
                            }
                            if (trashEntries.isEmpty()) {
                                Text(
                                    str(R.string.files_trash_empty_state),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.testTag("files-trash-empty-state"),
                                )
                            }
                            trashEntries.forEach { entry ->
                                TrashRow(
                                    entry,
                                    canMutate,
                                    onRestore = { restoreTrashEntry(it) },
                                    onPurge = { requestTrashDeletion(it) },
                                )
                            }
                        }
                    } else if (listingLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().testTag("files-directory-loading"))
                    } else if (loadError != null) {
                        Column {
                            Text(
                                loadError.orEmpty(),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.testTag("files-error"),
                            )
                            TextButton(
                                onClick = { reloadTick++ },
                                modifier = Modifier.testTag("files-directory-retry"),
                            ) { Text(str(SharedR.string.chat_retry)) }
                        }
                    } else if (visible.isEmpty()) {
                        Text(
                            str(
                                if (searchQuery.isBlank()) {
                                    R.string.files_empty_directory
                                } else {
                                    R.string.files_search_empty
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.testTag("files-empty"),
                        )
                    } else if (viewMode == ViewMode.LIST) {
                        com.helix.ui.shared.IndicatedLazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            items(visible.size, key = { visible[it].relativePath }) { index ->
                                val entry = visible[index]
                                FileRow(
                                    entry,
                                    selection = if (selected.isEmpty()) null else entry.relativePath in selected,
                                    parentPath =
                                        if (searching) {
                                            searchResultParent(
                                                entry.relativePath,
                                                currentPath,
                                            )
                                        } else {
                                            null
                                        },
                                    onToggle = { if (canMutate) toggleSelect(entry) },
                                    onClick = { if (selected.isEmpty()) onEntry(entry) else toggleSelect(entry) },
                                    onCopyFolder =
                                        if (entry.isDirectory && canMutate && !batchBusy) {
                                            { copyMove = CopyMoveTarget(move = false, listOf(entry.relativePath)) }
                                        } else {
                                            null
                                        },
                                    onCopyToHelix =
                                        if (canCopyToHelix(entry.relativePath)) {
                                            { requestCopyToHelix(entry.relativePath) }
                                        } else {
                                            null
                                        },
                                )
                            }
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 96.dp),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(visible, key = { it.relativePath }) { entry ->
                                GridFileItem(
                                    entry,
                                    selection = if (selected.isEmpty()) null else entry.relativePath in selected,
                                    parentPath =
                                        if (searching) {
                                            searchResultParent(
                                                entry.relativePath,
                                                currentPath,
                                            )
                                        } else {
                                            null
                                        },
                                    onToggle = { if (canMutate) toggleSelect(entry) },
                                    onClick = { if (selected.isEmpty()) onEntry(entry) else toggleSelect(entry) },
                                    onCopyFolder =
                                        if (entry.isDirectory && canMutate && !batchBusy) {
                                            { copyMove = CopyMoveTarget(move = false, listOf(entry.relativePath)) }
                                        } else {
                                            null
                                        },
                                    onCopyToHelix =
                                        if (canCopyToHelix(entry.relativePath)) {
                                            { requestCopyToHelix(entry.relativePath) }
                                        } else {
                                            null
                                        },
                                )
                            }
                        }
                    }
                }

                // 多选 action bar.
                if (selected.isNotEmpty() && !trashOpen && canMutate) {
                    Row(
                        modifier = Modifier.indicatedHorizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            str(R.string.files_selected_count, selected.size),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val selectedRels = selected.toList()
                        if (selectedRels.size == 1) {
                            TextButton(
                                onClick = {
                                    renameTarget =
                                        entries.firstOrNull { it.relativePath == selectedRels.single() }
                                },
                                modifier = Modifier.testTag("files-batch-rename"),
                            ) { Text(str(R.string.files_rename)) }
                        }
                        TextButton(
                            onClick = { copyMove = CopyMoveTarget(move = false, selectedRels) },
                            modifier = Modifier.testTag("files-batch-copy"),
                        ) {
                            Text(str(ConversationR.string.files_copy))
                        }
                        TextButton(
                            onClick = { copyMove = CopyMoveTarget(move = true, selectedRels) },
                            modifier = Modifier.testTag("files-batch-move"),
                        ) {
                            Text(str(R.string.files_move))
                        }
                        TextButton(
                            onClick = { requestDelete(selectedRels) },
                            modifier = Modifier.testTag("files-batch-trash"),
                        ) {
                            Text(str(R.string.files_delete))
                        }
                        TextButton(
                            onClick = { selected = emptySet() },
                            modifier = Modifier.testTag("files-batch-clear"),
                        ) {
                            Text(str(R.string.files_deselect))
                        }
                    }
                }
            }
        }
    }
}

internal fun searchResultParent(
    entryPath: String,
    searchRoot: String,
): String? {
    val path = if (searchRoot.isEmpty()) entryPath else entryPath.removePrefix("$searchRoot/")
    return path.substringBeforeLast('/', "").ifEmpty { null }
}

@Composable
@Suppress("FunctionName")
internal fun FileResultParent(path: String) {
    Text(
        path,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
