package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hilex.app.FeatureFiles
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileSourceKind
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.files.SafTreeScopeService
import com.hilex.ui.shared.IndicatedLazyColumn
import com.hilex.ui.shared.R as SharedR

typealias FileSelectionContent = @Composable ((FileScopePath) -> Unit, () -> Unit) -> Unit

/** A read-only presentation of the existing file manager, with no grant/mutation/Root controls. */
@Composable
@Suppress("FunctionName")
fun FileSelectionDialog(
    files: FileManagerService,
    trees: SafTreeScopeService,
    feature: FeatureFiles,
    selected: (FileScopePath) -> Unit,
    cancel: () -> Unit,
) {
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.systemBarsPadding().padding(12.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.files_choose_import), style = MaterialTheme.typography.titleLarge)
                    TextButton(cancel) { Text(stringResource(SharedR.string.common_cancel)) }
                }
                FilesScreen(files, trees, feature, onPickFile = selected)
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun FilesSelectionLayout(
    state: FilesScreenState,
    actions: FilesScreenActions,
    selected: (FileScopePath) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        if (state.homeOpen) {
            IndicatedLazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(
                    state.sources.filter { it.available && it.kind != FileSourceKind.ROOT },
                    key = { it.scopeId },
                ) { source ->
                    TextButton(
                        { state.openLocation(source.scopeId) },
                        Modifier.fillMaxWidth(),
                    ) { Text(source.displayName) }
                }
            }
        } else {
            if (!state.hasSelectedSource) {
                Text(stringResource(R.string.files_import_unavailable))
                TextButton({ state.goHome() }) { Text(stringResource(R.string.files_back)) }
                return@Column
            }
            TextButton({ state.goBack() }) { Text(stringResource(R.string.files_back)) }
            Text(state.currentSource.displayName + " / " + state.currentPath)
            OutlinedTextField(
                state.searchQuery,
                { state.searchQuery = it },
                label = { Text(stringResource(R.string.files_search)) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (state.loadError != null) {
                Text(stringResource(R.string.files_read_directory_error))
                TextButton({ state.reloadTick++ }) { Text(stringResource(SharedR.string.chat_retry)) }
            }
            val searching = state.searchQuery.isNotBlank()
            if (state.listingTruncated) {
                Text(stringResource(if (searching) R.string.files_search_partial else R.string.files_listing_partial))
            }
            IndicatedLazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(state.entries, key = { it.relativePath }) { entry ->
                    FileRow(
                        entry,
                        selection = null,
                        onToggle = {},
                        onClick = {
                            if (entry.isDirectory) {
                                actions.onEntry(entry)
                            } else {
                                selected(FileScopePath(state.selectedScopeId, entry.relativePath))
                            }
                        },
                        parentPath = if (searching) searchResultParent(entry.relativePath, state.currentPath) else null,
                    )
                }
            }
        }
    }
}
