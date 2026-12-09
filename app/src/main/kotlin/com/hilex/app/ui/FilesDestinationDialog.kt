package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.files.ConflictPolicy
import com.hilex.app.files.FileManagerService.FileEntry
import com.hilex.app.files.FileManagerService.FileOpResult
import com.hilex.app.files.FileSource
import com.hilex.app.files.FileSourceKind
import com.hilex.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

internal fun FilesScreenActions.transferDestinations(): List<FileSource> =
    state.sources.filter { target ->
        target.available && target.supportsMutation &&
            fileManager.supportsTransferPair(state.selectedScopeId, target.scopeId)
    }

@Composable
// Provider errors keep the picker open and disable confirmation.
@Suppress("FunctionName", "LongMethod")
internal fun FilesDestinationDialog(
    state: FilesScreenState,
    actions: FilesScreenActions,
    target: CopyMoveTarget,
) {
    val source = state.currentSource
    val locations = actions.transferDestinations()
    val initialScope = locations.find { it.scopeId == source.scopeId }?.scopeId
    var selectedScope by remember(target, source) { mutableStateOf(initialScope) }
    val location = locations.firstOrNull { it.scopeId == selectedScope }
    var directory by remember(selectedScope) { mutableStateOf("") }
    var creatingFolder by remember { mutableStateOf(false) }
    var policy by remember(target) { mutableStateOf(ConflictPolicy.ASK) }

    fun dismiss() {
        state.copyMove = null
    }
    val excluded = if (location?.scopeId == source.scopeId) target.sourceRels else emptyList()
    val folders by loadDestinationFolders(actions, location, directory, excluded)
    val canConfirm = folders?.isSuccess == true && location.acceptsFilesAt(directory)
    if (creatingFolder && location != null) {
        DestinationNewFolder(actions, location, directory, dismiss = { creatingFolder = false }) { createdPath ->
            directory = createdPath
            creatingFolder = false
        }
        return
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(actions.str(if (target.move) R.string.files_move_selected else R.string.files_copy_selected)) },
        text = {
            Column {
                if (location == null) {
                    DestinationLocations(locations, actions) { selectedScope = it }
                } else {
                    Text(listOf(location.displayName, directory).filter { it.isNotEmpty() }.joinToString(" / "))
                    DestinationParentButton(actions, directory) { parent ->
                        if (parent == null) selectedScope = null else directory = parent
                    }
                    val showLoading = showLocalLoading(folders == null, location, directory, excluded)
                    DestinationFolders(folders, showLoading, actions) { directory = it }
                    TextButton(
                        { creatingFolder = true },
                        enabled = canConfirm,
                        modifier = Modifier.testTag("files-dest-new-folder"),
                    ) { Text(actions.str(R.string.files_new_folder_button)) }
                    DestinationPolicy(policy, actions) { policy = it }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val destination = location ?: return@TextButton
                    dismiss()
                    actions.startCopyMove(target, source.scopeId, destination, directory, policy)
                },
                enabled = canConfirm,
                modifier = Modifier.testTag("files-dest-confirm"),
            ) { Text(actions.str(if (target.move) R.string.files_dest_move_here else R.string.files_dest_copy_here)) }
        },
        dismissButton = {
            TextButton(::dismiss, modifier = Modifier.testTag("files-dest-cancel")) {
                Text(actions.str(SharedR.string.common_cancel))
            }
        },
        modifier = Modifier.testTag("files-dest-dialog"),
    )
}

private fun FileSource?.acceptsFilesAt(directory: String): Boolean =
    this != null && (directory.isNotEmpty() || kind != FileSourceKind.WORKSPACE)

@Composable
@Suppress("FunctionName")
private fun DestinationParentButton(
    actions: FilesScreenActions,
    directory: String,
    navigate: (String?) -> Unit,
) {
    val atRoot = directory.isEmpty()
    TextButton(
        { navigate(directory.takeUnless { atRoot }?.substringBeforeLast('/', "")) },
        modifier = Modifier.testTag("files-dest-up"),
    ) {
        Text(actions.str(if (atRoot) R.string.files_dest_locations else R.string.files_dest_parent))
    }
}

@Composable
@Suppress("TooGenericExceptionCaught") // Provider errors leave confirmation disabled.
private fun loadDestinationFolders(
    actions: FilesScreenActions,
    location: FileSource?,
    directory: String,
    excluded: List<String>,
): State<Result<List<FileEntry>>?> =
    key(location, directory, excluded) {
        produceState<Result<List<FileEntry>>?>(null) {
            if (location == null) return@produceState
            value =
                try {
                    Result.success(
                        withContext(Dispatchers.IO) {
                            actions.fileManager
                                .list(location.scopeId, directory)
                                .filter { it.isDirectory && it.relativePath !in excluded }
                        },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
        }
    }

@Composable
@Suppress("FunctionName")
private fun DestinationLocations(
    locations: List<FileSource>,
    actions: FilesScreenActions,
    choose: (String) -> Unit,
) {
    Column(Modifier.heightIn(max = 280.dp).indicatedVerticalScroll(rememberScrollState())) {
        if (locations.isEmpty()) Text(actions.str(R.string.files_access_failed))
        locations.forEach { source ->
            TextButton(
                { choose(source.scopeId) },
                modifier = Modifier.fillMaxWidth().testTag("files-dest-location-${source.scopeId}"),
            ) { Text(source.displayName) }
        }
    }
}

@Composable
@Suppress("FunctionName", "LongParameterList")
private fun DestinationNewFolder(
    actions: FilesScreenActions,
    source: FileSource,
    directory: String,
    dismiss: () -> Unit,
    created: (String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text(actions.str(R.string.files_new_folder_title)) },
        text = {
            OutlinedTextField(
                name,
                {
                    name = it
                    failed = false
                },
                enabled = !busy,
                singleLine = true,
                label = { Text(actions.str(R.string.files_new_name)) },
                isError = failed,
                supportingText = if (failed) ({ Text(actions.str(R.string.files_access_failed)) }) else null,
                modifier = Modifier.testTag("files-dest-folder-name"),
            )
        },
        confirmButton = {
            val chosen = name.trim()
            TextButton(
                onClick = {
                    busy = true
                    scope.launch {
                        val result =
                            withContext(Dispatchers.IO) {
                                actions.fileManager.makeDirectory(source.scopeId, directory, chosen)
                            }
                        busy = false
                        if (result is FileOpResult.Ok) created(result.destinationRelativePath) else failed = true
                    }
                },
                enabled =
                    !busy && chosen.isNotEmpty() && chosen !in listOf(".", "..") &&
                        '/' !in chosen && '\\' !in chosen,
                modifier = Modifier.testTag("files-dest-create-folder"),
            ) { Text(actions.str(R.string.files_confirm)) }
        },
        dismissButton = {
            TextButton(dismiss, enabled = !busy) { Text(actions.str(SharedR.string.common_cancel)) }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun DestinationFolders(
    folders: Result<List<FileEntry>>?,
    showLoading: Boolean,
    actions: FilesScreenActions,
    open: (String) -> Unit,
) {
    Column(Modifier.heightIn(max = 240.dp).indicatedVerticalScroll(rememberScrollState())) {
        when {
            folders == null -> {
                if (showLoading) Text(actions.str(R.string.files_sources_loading))
            }

            folders.isFailure -> {
                Text(actions.str(R.string.files_access_failed))
            }

            else -> {
                folders.getOrThrow().forEach { folder ->
                    TextButton(
                        { open(folder.relativePath) },
                        modifier = Modifier.fillMaxWidth().testTag("files-dest-folder-${folder.name}"),
                    ) { Text(folder.name) }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun DestinationPolicy(
    policy: ConflictPolicy,
    actions: FilesScreenActions,
    select: (ConflictPolicy) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        TextButton({ expanded = true }, modifier = Modifier.testTag("files-dest-policy")) {
            Text(actions.str(R.string.files_conflict_policy) + " · " + actions.str(policyLabel(policy)))
        }
        DropdownMenu(expanded, { expanded = false }) {
            ConflictPolicy.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(actions.str(policyLabel(option))) },
                    onClick = {
                        expanded = false
                        select(option)
                    },
                    modifier = Modifier.testTag("files-policy-${option.name}"),
                )
            }
        }
    }
}
