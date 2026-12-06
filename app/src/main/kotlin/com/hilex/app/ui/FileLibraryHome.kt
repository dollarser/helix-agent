package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.app.files.FileLibrary
import com.hilex.app.files.FileManagerService.FileEntry
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.IndicatedLazyColumn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

@Suppress("TooGenericExceptionCaught")
internal fun FilesScreenActions.updateLibrary(
    onFailure: () -> Unit = {},
    action: FileLibrary.() -> Unit,
) {
    scope.launch {
        try {
            withContext(Dispatchers.IO) { fileManager.library.action() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state.status = str(R.string.files_library_failed)
            onFailure()
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FileFavoriteAction(
    path: FileScopePath,
    directory: Boolean,
    actions: FilesScreenActions,
    menuItem: Boolean = false,
    onSelected: () -> Unit = {},
) {
    val library by actions.fileManager.library.state
        .collectAsStateWithLifecycle()
    LaunchedEffect(actions.fileManager) { actions.updateLibrary { load() } }
    var failed by remember(path) { mutableStateOf(false) }
    val favorite = library.favorites.any { it.reference == path.toModelReference() }
    val label = stringResource(if (favorite) R.string.files_unfavorite else R.string.files_favorite)
    val tag = if (directory) "files-favorite-directory" else "files-favorite-file"
    val toggle = {
        failed = false
        actions.updateLibrary(onFailure = { failed = true }) { toggleFavorite(path, directory) }
        onSelected()
    }
    if (menuItem) {
        FilesMenuRow(label, tag, onClick = toggle)
    } else {
        TextButton(toggle, modifier = Modifier.testTag(tag)) { Text(label) }
    }
    if (failed) Text(stringResource(R.string.files_library_failed))
}

@Composable
@Suppress("FunctionName")
internal fun FileLibraryHome(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    val library by actions.fileManager.library.state
        .collectAsStateWithLifecycle()
    LaunchedEffect(actions.fileManager) { actions.updateLibrary { load() } }
    FileLibrarySection(R.string.files_favorites, library.favorites, state, actions)
    TextButton(
        state::openRecent,
        modifier = Modifier.fillMaxWidth().testTag("files-recent-open"),
    ) {
        Text(stringResource(R.string.files_recent_opened), Modifier.weight(1f))
        Text("›")
    }
}

@Composable
@Suppress("FunctionName")
private fun FileLibrarySection(
    title: Int,
    entries: List<FileLibrary.Entry>,
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    var expanded by remember(title) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.files_library_empty),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        (if (expanded) entries else entries.take(4)).forEach { entry ->
            FileLibraryRow(entry, state, actions)
        }
        if (entries.size > 4) {
            TextButton({ expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.files_library_less else R.string.files_library_more))
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FilesRecent(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    val library by actions.fileManager.library.state
        .collectAsStateWithLifecycle()
    LaunchedEffect(actions.fileManager) { actions.updateLibrary { load() } }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).testTag("files-recent-screen")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileIconButton(R.drawable.ic_user_back, SharedR.string.common_back, "files-recent-back", state::goHome)
            Text(stringResource(R.string.files_recent_opened), style = MaterialTheme.typography.titleLarge)
        }
        state.status?.let { Text(it, Modifier.testTag("files-recent-status")) }
        IndicatedLazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("files-recent-list")) {
            if (library.recent.isEmpty()) {
                item { Text(stringResource(R.string.files_library_empty)) }
            }
            items(library.recent, key = { it.reference }) { entry ->
                FileLibraryRow(entry, state, actions, fromRecent = true)
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun FileLibraryRow(
    entry: FileLibrary.Entry,
    state: FilesScreenState,
    actions: FilesScreenActions,
    fromRecent: Boolean = false,
) {
    val path = entry.path
    val source = state.sources.firstOrNull { it.scopeId == path.scopeId }
    Row(Modifier.fillMaxWidth()) {
        TextButton(
            { actions.openLibraryEntry(entry, fromRecent) },
            modifier = Modifier.weight(1f).testTag("files-library-entry-${path.name}"),
        ) {
            Column {
                Text(if (path.isRoot) source?.displayName ?: stringResource(R.string.chat_directory) else path.name)
                Text(
                    (source?.displayName ?: stringResource(R.string.workspace_unavailable)) + " / " +
                        path.parent.relativePath,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        TextButton(
            { actions.updateLibrary { forget(entry) } },
            modifier = Modifier.testTag("files-library-forget-${path.name}"),
        ) {
            Text(stringResource(R.string.files_library_forget))
        }
    }
}

@Suppress("TooGenericExceptionCaught") // An unavailable reference remains removable; never retarget it.
private fun FilesScreenActions.openLibraryEntry(
    entry: FileLibrary.Entry,
    fromRecent: Boolean,
) {
    val path = entry.path
    scope.launch {
        try {
            val sources = withContext(Dispatchers.IO) { fileManager.sources() }
            check(sources.any { it.scopeId == path.scopeId && it.available })
            val file =
                withContext(Dispatchers.IO) {
                    if (entry.directory) {
                        fileManager.listing(path.scopeId, path.relativePath)
                        null
                    } else {
                        val info = fileManager.fileInfo(path.scopeId, path.relativePath)
                        FileEntry(path.name, path.relativePath, false, info.sizeBytes, info.mtimeEpochMillis)
                    }
                }
            if (fromRecent && (!state.recentOpen || state.openFile != null)) return@launch
            state.replaceSources(sources)
            state.openLocation(
                path.scopeId,
                if (entry.directory) path.relativePath else path.parent.relativePath,
                fromHome = true,
            )
            if (fromRecent) {
                if (entry.directory) state.returnToRecent = true else state.openRecent()
            }
            state.openFile = file
            if (entry.directory) updateLibrary { visited(path, true) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state.status = str(R.string.files_library_unavailable)
        }
    }
}
