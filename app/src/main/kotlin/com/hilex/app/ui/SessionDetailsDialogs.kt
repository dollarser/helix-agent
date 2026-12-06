package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileSource
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongParameterList")
internal fun SessionDirectoryDialog(
    files: FileManagerService,
    onDismiss: () -> Unit,
    allowIndependent: Boolean = true,
    initialReference: String? = null,
    projectDirectory: String? = null,
    onChoose: suspend (String?) -> Boolean,
) {
    WorkspaceDirectoryDialog(files, onDismiss, allowIndependent, initialReference, projectDirectory) { reference, _ ->
        onChoose(reference)
    }
}

@Composable
// One bounded picker owns navigation, loading and awaited saving; cancellation never reports success.
@Suppress(
    "FunctionName",
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooGenericExceptionCaught",
    "SwallowedException",
)
internal fun WorkspaceDirectoryDialog(
    files: FileManagerService,
    onDismiss: () -> Unit,
    allowIndependent: Boolean,
    initialReference: String?,
    projectDirectory: String? = null,
    externalOnly: Boolean = false,
    writableOnly: Boolean = false,
    systemPicker: (() -> Unit)? = null,
    helixRoot: (() -> Unit)? = null,
    pickerError: Int? = null,
    pickerBusy: Boolean = false,
    onChoose: suspend (String?, String?) -> Boolean,
) {
    var sources by remember { mutableStateOf(emptyList<FileSource>()) }
    var selectedReference by androidx.compose.runtime.saveable.rememberSaveable(initialReference) {
        mutableStateOf(initialReference)
    }
    val path = selectedReference?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() }
    var entries by remember { mutableStateOf(emptyList<FileManagerService.FileEntry>()) }
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    var submitting by remember { mutableStateOf(false) }
    val saving = submitting || pickerBusy
    var access by remember { mutableStateOf<com.hilex.app.files.WorkspaceAccessReport?>(null) }
    var alternative by remember { mutableStateOf<String?>(null) }
    var directoryLocation by remember(path) { mutableStateOf<String?>(null) }
    var truncated by remember { mutableStateOf(false) }
    val requestStorage = rememberWorkspaceStoragePermission { retry++ }
    WorkspaceStorageResume { retry++ }
    val scope = rememberCoroutineScope()
    val choose: (String?) -> Unit = { reference ->
        if (!saving) {
            scope.launch {
                submitting = true
                try {
                    val sourceName = sources.firstOrNull { it.scopeId == path?.scopeId }?.displayName
                    failed = !onChoose(reference, sourceName)
                    if (!failed) onDismiss()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed = true
                } finally {
                    submitting = false
                }
            }
        }
    }
    LaunchedEffect(path, retry) {
        ready = false
        failed = false
        access = null
        alternative = null
        directoryLocation = null
        truncated = false
        try {
            val location = withContext(Dispatchers.IO) { files.directoryChoices(path) }
            sources =
                location.sources.filter { !writableOnly || it.supportsMutation }.filter { source ->
                    !externalOnly ||
                        when (source.kind) {
                            com.hilex.app.files.FileSourceKind.WORKSPACE -> source.registeredRoot != null
                            com.hilex.app.files.FileSourceKind.SAF, com.hilex.app.files.FileSourceKind.ALL_FILES -> true
                            com.hilex.app.files.FileSourceKind.ROOT -> false
                        }
                }
            directoryLocation = location.location
            entries = location.entries
            access = location.access
            alternative = location.localAlternative.takeUnless { externalOnly }
            val sourceAvailable = sources.any { it.scopeId == path?.scopeId && it.available }
            if (externalOnly && path != null && !sourceAvailable) {
                selectedReference = null
                return@LaunchedEffect
            }
            truncated = location.truncated
            ready = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true // scoped service failure; no raw paths or provider exceptions in UI
        }
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.chat_directory)) },
        text = {
            Column(Modifier.heightIn(min = 360.dp, max = 360.dp).indicatedVerticalScroll(rememberScrollState())) {
                if (path == null) {
                    helixRoot?.let { open ->
                        TextButton(open, enabled = !saving, modifier = Modifier.testTag("project-helix-folder")) {
                            Text(stringResource(R.string.project_helix_directory))
                        }
                    }
                }
                systemPicker?.let { pick ->
                    TextButton(
                        pick,
                        enabled = !saving,
                        modifier = Modifier.testTag("project-system-folder"),
                    ) {
                        Text(stringResource(R.string.project_system_folder))
                    }
                }
                pickerError?.let { Text(stringResource(it)) }
                val current = path
                ProjectDirectoryOption(projectDirectory, !saving) { choose(it) }
                IndependentDirectoryOption(allowIndependent, !saving) { choose(null) }
                if (current == null) {
                    WorkspaceRootChoices(sources, ready, !saving, requestStorage) {
                        selectedReference = it.toModelReference()
                    }
                } else {
                    ScopedPathText(
                        current.toModelReference(),
                        sources.firstOrNull { it.scopeId == current.scopeId }?.displayName,
                        detailsText = directoryLocation,
                    )
                    TextButton({
                        selectedReference =
                            if (current.relativePath.isEmpty()) {
                                null
                            } else {
                                FileScopePath(
                                    current.scopeId,
                                    current.relativePath.substringBeforeLast('/', ""),
                                ).toModelReference()
                            }
                    }, enabled = !saving) { Text(stringResource(R.string.chat_directory_parent)) }
                    WorkspaceAccessText(access, showCopyHint = true)
                    if (truncated) Text(stringResource(R.string.files_listing_partial))
                    WorkspaceLocalAlternative(alternative, !saving) { selectedReference = it }
                    if (ready) {
                        entries.filter { it.isDirectory }.forEach { entry ->
                            TextButton(
                                {
                                    selectedReference =
                                        FileScopePath(current.scopeId, entry.relativePath).toModelReference()
                                },
                                enabled = !saving,
                            ) {
                                Text(entry.name)
                            }
                        }
                    }
                }
                if (failed) {
                    Text(stringResource(ConversationR.string.chat_directory_failed))
                    TextButton({ retry++ }, enabled = !saving, modifier = Modifier.testTag("session-directory-retry")) {
                        Text(stringResource(SharedR.string.chat_retry))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                { choose(path?.toModelReference()) },
                enabled = path != null && ready && !saving,
                modifier = Modifier.testTag("session-directory-confirm"),
            ) {
                Text(stringResource(R.string.chat_directory_choose))
            }
        },
        dismissButton = {
            TextButton(onDismiss, enabled = !saving, modifier = Modifier.testTag("session-directory-cancel")) {
                Text(stringResource(SharedR.string.common_cancel))
            }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun IndependentDirectoryOption(
    visible: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
) {
    if (visible) {
        TextButton(onChoose, enabled = enabled, modifier = Modifier.testTag("session-directory-private")) {
            Text(stringResource(R.string.chat_directory_none))
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun WorkspaceStorageEntry(
    enabled: Boolean,
    available: Boolean?,
    onRequest: () -> Unit,
) {
    if (available == false) Text(stringResource(R.string.workspace_storage_permission_needed))
    TextButton(onRequest, enabled = enabled, modifier = Modifier.testTag("workspace-storage-permission")) {
        Text(stringResource(R.string.workspace_permission_action))
    }
}

@Composable
@Suppress("FunctionName")
private fun WorkspaceLocalAlternative(
    reference: String?,
    enabled: Boolean,
    onChoose: (String) -> Unit,
) {
    if (reference != null) {
        TextButton({ onChoose(reference) }, enabled = enabled, modifier = Modifier.testTag("workspace-use-real-path")) {
            Text(stringResource(R.string.workspace_use_real_path))
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun WorkspaceStorageResume(onResume: () -> Unit) {
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val current by androidx.compose.runtime.rememberUpdatedState(onResume)
    androidx.compose.runtime.DisposableEffect(lifecycle) {
        val observer =
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) current()
            }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
}

@Composable
@Suppress("FunctionName")
private fun WorkspaceSourceChoices(
    sources: List<FileSource>,
    enabled: Boolean,
    onChoose: (FileScopePath) -> Unit,
) {
    var query by androidx.compose.runtime.saveable
        .rememberSaveable { mutableStateOf("") }
    OutlinedTextField(
        query,
        { query = it },
        label = { Text(stringResource(R.string.files_workspace_search)) },
        enabled = enabled,
        singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("session-directory-search"),
    )
    val ordinals = remember(sources) { workspaceOrdinals(sources) }
    val matches = sources.filter { it.matchesWorkspaceQuery(query) }
    if (query.isNotEmpty() && matches.isEmpty()) Text(stringResource(R.string.files_workspaces_empty))
    matches.forEach { source ->
        TextButton(
            { onChoose(FileScopePath(source.scopeId, "")) },
            enabled = enabled && source.available,
            modifier = Modifier.testTag("session-directory-source-${source.scopeId}"),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(source.displayName)
                Text(
                    workspaceSourceDetail(source, ordinals[source.scopeId]),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!source.available) Text(stringResource(R.string.workspace_unavailable))
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ProjectDirectoryOption(
    reference: String?,
    enabled: Boolean,
    onChoose: (String) -> Unit,
) {
    reference?.let {
        TextButton({ onChoose(it) }, enabled = enabled, modifier = Modifier.testTag("session-directory-project")) {
            Text(stringResource(R.string.workspace_use_project_directory))
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun WorkspaceRootChoices(
    sources: List<FileSource>,
    ready: Boolean,
    enabled: Boolean,
    onRequest: () -> Unit,
    onChoose: (FileScopePath) -> Unit,
) {
    val available =
        if (ready) {
            sources.any {
                com.hilex.app.files.SharedStorageAccess
                    .isScope(it.scopeId)
            }
        } else {
            null
        }
    WorkspaceStorageEntry(enabled, available, onRequest)
    WorkspaceSourceChoices(sources, enabled, onChoose)
}
