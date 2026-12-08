package com.hilex.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.indicatedHorizontalScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun FilesLocationBar(
    state: FilesScreenState,
    actions: FilesScreenActions,
    openTerminal: ((String) -> Unit)?,
) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FilesHomeButton(state)
            Box(Modifier.weight(1f)) {
                TextButton({ state.sourcesOpen = true }, modifier = Modifier.testTag("files-location-picker")) {
                    Text(state.currentSource.displayName + " ▾", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                FilesLocationMenu(state)
            }
            FileIconButton(SharedR.drawable.ic_files_search, R.string.files_search, "files-search-open") {
                state.searchOpen = !state.searchOpen
                state.searchQuery = ""
            }
            FileIconButton(SharedR.drawable.ic_chat_more, R.string.files_controls, "files-controls-open") {
                state.controlsOpen =
                    true
            }
        }
        if (state.searchOpen) {
            OutlinedTextField(
                state.searchQuery,
                { state.searchQuery = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.files_search)) },
                modifier = Modifier.fillMaxWidth().testTag("files-search-query"),
            )
        }
        if (!state.trashOpen) FilesCurrentPath(state, actions)
        Text(
            stringResource(R.string.files_current_source, state.currentSource.displayName) + " · " +
                stringResource(R.string.files_directory_count, state.entries.size) +
                if (state.canMutate) "" else stringResource(R.string.files_read_only_suffix),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("files-source-current"),
        )
    }
    if (state.controlsOpen) FilesOptionsDialog(state, actions, openTerminal)
}

@Composable
@Suppress("FunctionName", "DEPRECATION")
private fun FilesCurrentPath(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    val path = FileScopePath(state.selectedScopeId, state.currentPath)
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        key(path) {
            Row(
                Modifier
                    .weight(1f)
                    .indicatedHorizontalScroll(rememberScrollState(), reverseScrolling = true)
                    .testTag("files-breadcrumb"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("/", Modifier.padding(start = 8.dp))
                val parts = path.relativePath.split('/').filter { it.isNotEmpty() }
                val firstNavigable = state.homeEntryPath.orEmpty().count { it == '/' }
                parts.forEachIndexed { index, part ->
                    if (index > 0) Text("/")
                    if (index == parts.lastIndex) {
                        Text(
                            part,
                            Modifier.padding(horizontal = 8.dp).testTag("files-directory-name"),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    } else if (index < firstNavigable) {
                        Text(part, Modifier.padding(horizontal = 8.dp))
                    } else {
                        BreadcrumbCrumb(part) { state.navigateDirectory(parts.take(index + 1).joinToString("/")) }
                    }
                }
            }
        }
        FileIconButton(SharedR.drawable.ic_chat_copy, R.string.workspace_copy_location, "files-copy-path") {
            actions.scope.launch {
                val text = withContext(Dispatchers.IO) { actions.fileManager.directoryClipboardText(path) }
                if (text != null) {
                    clipboard.setText(AnnotatedString(text))
                } else {
                    state.status = actions.str(R.string.workspace_unavailable)
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun FilesLocationMenu(state: FilesScreenState) {
    DropdownMenu(state.sourcesOpen, { state.sourcesOpen = false }) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.files_session_workspaces)) },
            onClick = { state.openWorkspaces() },
            modifier = Modifier.testTag("files-workspaces-picker"),
        )
        state.locations.forEach { source ->
            DropdownMenuItem(
                text = { Text(source.displayName) },
                onClick = { state.openLocation(source.scopeId) },
                modifier = Modifier.testTag("files-source-${source.scopeId}"),
            )
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FilesHomeButton(state: FilesScreenState) {
    FileIconButton(R.drawable.ic_files_home, R.string.files_home, "files-home-open") { state.goHome() }
}

@Composable
@Suppress("FunctionName")
internal fun FileIconButton(
    icon: Int,
    label: Int,
    tag: String,
    action: () -> Unit,
) {
    IconButton(action, modifier = Modifier.size(48.dp).testTag(tag)) {
        Icon(painterResource(icon), stringResource(label))
    }
}
