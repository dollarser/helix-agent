package com.hilex.app.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.FeatureFiles
import com.hilex.app.R
import com.hilex.app.files.ExportTarget
import com.hilex.app.files.FileManagerService
import com.hilex.feature.files.SafTreeScopeService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

// Explicit route capabilities and picker lifecycles; selection never grants access.
@Composable
@Suppress("FunctionName", "LongParameterList", "LongMethod", "CyclomaticComplexMethod")
fun FilesScreen(
    fileManager: FileManagerService,
    safTree: SafTreeScopeService,
    featureFiles: FeatureFiles,
    terminalAvailable: Boolean = false,
    initialDirectory: com.hilex.core.workspace.FileScopePath? = null,
    handoff: FileConversationHandoff? = null,
    initialFile: com.hilex.core.workspace.FileScopePath? = null,
    onPickFile: ((com.hilex.core.workspace.FileScopePath) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val state = rememberFilesScreenState(fileManager, initialDirectory, initialFile)
    if (state.syncOpen) DirectorySyncDialog(fileManager) { state.syncOpen = false }
    val openSharedStorage = rememberSharedStorageNavigation(state, fileManager)
    val actions = FilesScreenActions(state, fileManager, safTree, featureFiles, scope, context, resources)
    BackHandler(enabled = !state.homeOpen) { state.goBack() }
    if (onPickFile != null) {
        FilesSelectionEffects(state, actions, onPickFile)
        return
    }
    with(actions) {
        with(state) {
            val treePicker =
                rememberLauncherForActivityResult(WorkspaceTreePicker()) { result ->
                    result?.data?.let { uri -> grantTree(uri, result.flags) }
                }
            val exportMime =
                fileInfo?.mimeType?.takeUnless { it == "application/octet-stream" }
                    ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                        exportFile?.name?.substringAfterLast('.', "")?.lowercase(),
                    )
                    ?: if (fileInfo?.isText == true) "text/plain" else "application/octet-stream"
            val exportContract = remember(exportMime) { ActivityResultContracts.CreateDocument(exportMime) }
            val exportDocPicker =
                rememberLauncherForActivityResult(exportContract) { uri ->
                    if (uri != null) {
                        exportFile?.let { file ->
                            val label = uri.lastPathSegment ?: str(R.string.files_new_document_fallback)
                            runExport(file.relativePath, ExportTarget.Document(uri.toString(), label), exportPolicy)
                        }
                    }
                }
            FilesDirectoryEffects(state, actions)
            FilesPreviewEffects(state, actions)
            FilesScopeEffects(state, actions)
            if (filesSourcePending(state)) return
            Column {
                if (!state.homeOpen && !state.recentOpen && handoff != null) {
                    FileDirectoryTask(state, handoff)
                }
                FilesRecoverableLayout(state, actions, openSharedStorage, terminalAvailable)
            }
            state.FilesViewer(actions, handoff)
            FilesMutationDialogs(state, actions)
            WorkspaceCleanupDialog(state, actions)
            FilesExportDialog(state, actions) { exportDocPicker.launch(it) }
            FilesSafDialog(state, actions) { treePicker.launch(null) }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun filesSourcePending(state: FilesScreenState): Boolean {
    if (state.hasSelectedSource) return false
    Column {
        val status = state.status
        if (status != null) {
            Text(status)
            TextButton({ state.reloadTick++ }) { Text(stringResource(SharedR.string.chat_retry)) }
        } else if (showLocalLoading(true, state, state.reloadTick)) {
            Text(stringResource(R.string.files_sources_loading))
        }
    }
    return true
}

@Composable
@Suppress("FunctionName")
private fun FilesRecoverableLayout(
    state: FilesScreenState,
    actions: FilesScreenActions,
    openSharedStorage: (String) -> Unit,
    terminalAvailable: Boolean,
) {
    val context = LocalContext.current
    val openTerminal: ((String) -> Unit)? =
        if (terminalAvailable) {
            { directory ->
                com.hilex.app.terminal.ManualTerminalModule
                    .open(context, directory)
            }
        } else {
            null
        }
    Box(Modifier.fillMaxSize()) {
        FilesScreenLayout(state, actions, openSharedStorage, openTerminal)
    }
}

@Composable
private fun rememberFilesScreenState(
    fileManager: FileManagerService,
    initialDirectory: com.hilex.core.workspace.FileScopePath?,
    initialFile: com.hilex.core.workspace.FileScopePath?,
): FilesScreenState {
    val state =
        androidx.compose.runtime.saveable.rememberSaveable(
            fileManager,
            initialDirectory,
            initialFile,
            saver = filesNavigationSaver(fileManager),
        ) {
            FilesScreenState(fileManager).apply {
                initialDirectory?.let {
                    selectedScopeId = it.scopeId
                    currentPath = it.relativePath
                    homeOpen = false
                }
                initialFile?.let {
                    openFile = FileManagerService.FileEntry(it.name, it.relativePath, false, 0, 0)
                }
            }
        }
    return state
}

@Composable
@Suppress("FunctionName")
private fun FilesSelectionEffects(
    state: FilesScreenState,
    actions: FilesScreenActions,
    selected: (com.hilex.core.workspace.FileScopePath) -> Unit,
) {
    FilesScopeEffects(state, actions)
    FilesDirectoryEffects(state, actions)
    FilesSelectionLayout(state, actions, selected)
}
