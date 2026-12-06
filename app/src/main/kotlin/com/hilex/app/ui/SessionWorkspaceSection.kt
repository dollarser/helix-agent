package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.files.FileSource
import com.hilex.app.files.WorkspaceAccessReport
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.hilex.ui.shared.R as SharedR

private data class WorkspaceObservation(
    val source: FileSource? = null,
    val access: WorkspaceAccessReport? = null,
    val issue: Int? = null,
    val location: String? = null,
)

@Suppress("TooGenericExceptionCaught") // Provider errors are not evidence of a missing source.
private fun observeWorkspace(files: FileManagerService, reference: String): WorkspaceObservation {
    var source: FileSource? = null
    return try {
        val path = FileScopePath.fromModelReference(reference)
        source = files.sources().firstOrNull { it.scopeId == path.scopeId }
        if (source?.available == true) {
            WorkspaceObservation(
                source,
                files.inspectWorkspace(reference),
                location = files.directoryClipboardText(path),
            )
        } else {
            WorkspaceObservation(source, issue = R.string.workspace_unavailable)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        WorkspaceObservation(source, issue = R.string.workspace_inspection_failed)
    }
}

/** Bounded, wrapping directory details; storage access stays behind the Files application facade. */
@Composable
@Suppress("FunctionName", "LongParameterList", "LongMethod")
internal fun SessionWorkspaceSection(
    files: FileManagerService,
    reference: String?,
    enabled: Boolean,
    sessionId: String? = null,
    projectDirectory: String? = null,
    projectName: String? = null,
    onChoose: () -> Unit,
) {
    var observed by remember(files, reference) { mutableStateOf(WorkspaceObservation()) }
    var retry by remember(reference) { mutableStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, files, reference, retry) {
        if (reference != null) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                observed = WorkspaceObservation()
                observed = withContext(Dispatchers.IO) { observeWorkspace(files, reference) }
            }
        }
    }
    val source = observed.source
    var menu by remember(reference) { mutableStateOf(false) }
    var details by remember(reference) { mutableStateOf(false) }
    val path = reference?.let { runCatching { FileScopePath.fromModelReference(it) }.getOrNull() }
    val label = workingDirectoryLabel(reference, source, sessionId, projectDirectory, projectName)
    val location =
        path?.relativePath?.takeIf { it.isNotEmpty() }?.let {
            "$label / $it"
        } ?: label
    Column {
        SettingsEntryRow(
            stringResource(R.string.chat_directory),
            R.drawable.ic_files_folder,
            { menu = true },
            Modifier.testTag("session-settings-directory"),
            location.takeIf { it.isNotBlank() },
            true,
            subtitleMaxLines = 2,
        )
        val issue = observed.issue
        if (issue != null) {
            Text(stringResource(issue), color = MaterialTheme.colorScheme.error)
            if (issue == R.string.workspace_inspection_failed) {
                TextButton({ retry++ }) { Text(stringResource(SharedR.string.chat_retry)) }
            }
        } else if (source?.supportsMutation == false) {
            Text(stringResource(R.string.workspace_read_only))
        }
    }
    if (menu) {
        AlertDialog(
            onDismissRequest = { menu = false },
            title = { Text(stringResource(R.string.chat_directory)) },
            text = {
                Column {
                    SettingsEntryRow(
                        stringResource(R.string.workspace_change_directory),
                        R.drawable.ic_files_folder,
                        {
                            menu = false
                            onChoose()
                        },
                        Modifier.testTag("session-directory-change"),
                        enabled = enabled,
                    )
                    SettingsEntryRow(
                        stringResource(R.string.workspace_location_details),
                        R.drawable.ic_location_info,
                        {
                            menu = false
                            details = true
                        },
                        Modifier.testTag("session-directory-details"),
                    )
                }
            },
            confirmButton = {
                TextButton({ menu = false }) { Text(stringResource(SharedR.string.chat_details_close)) }
            },
        )
    }
    if (details) {
        SessionLocationDetails(location, observed) { details = false }
    }
}

@Composable
@Suppress("FunctionName")
private fun SessionLocationDetails(
    label: String,
    observed: WorkspaceObservation,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.workspace_location_details)) },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                SelectionContainer { Text(observed.location ?: label) }
                observed.location?.let {
                    TextButton({ clipboard.setText(AnnotatedString(it)) }) {
                        Text(stringResource(R.string.workspace_copy_location))
                    }
                }
                Text(stringResource(R.string.workspace_directory_purpose))
                Text(stringResource(R.string.workspace_internal_storage_help))
                WorkspaceAccessDetails(observed)
                Text(stringResource(R.string.workspace_binding_help))
            }
        },
        confirmButton = {
            TextButton(onDismiss) { Text(stringResource(SharedR.string.chat_details_close)) }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun WorkspaceAccessDetails(observed: WorkspaceObservation) {
    val source = observed.source
    val access = observed.access
    val backend = source?.workspaceBackend
    if (backend != null) {
        Text(
            stringResource(
                if (backend ==
                    "SAF"
                ) {
                    R.string.workspace_document_backend
                } else {
                    R.string.workspace_path_backend
                },
            ),
        )
    }
    if (observed.issue != null) {
        Text(stringResource(observed.issue))
    } else if (access != null) {
        Text(
            stringResource(
                if (source?.supportsMutation ==
                    true
                ) {
                    R.string.workspace_operation_checks
                } else {
                    R.string.workspace_read_only
                },
            ),
        )
    }
    WorkspaceAccessText(access)
    if (access?.directPath == true) Text(stringResource(R.string.workspace_private_build_help))
}

@Composable
@Suppress("FunctionName")
internal fun WorkspaceAccessText(
    access: com.hilex.app.files.WorkspaceAccessReport?,
    showCopyHint: Boolean = false,
) {
    access?.let { observed ->
        Text(
            stringResource(
                if (observed.directPath) R.string.workspace_direct_observed else R.string.workspace_saf_observed,
            ),
            modifier = Modifier.testTag("directory-access-capability"),
        )
        if (showCopyHint && !observed.directPath) Text(stringResource(R.string.workspace_cli_explicit_copy))
        Text(
            stringResource(
                if (observed.writeAdvertised) R.string.workspace_write_hint else R.string.workspace_read_only,
            ),
        )
    }
}

@Composable
private fun workingDirectoryLabel(
    reference: String?,
    source: FileSource?,
    sessionId: String?,
    projectDirectory: String?,
    projectName: String?,
): String =
    when {
        reference == projectDirectory && projectName != null -> {
            stringResource(R.string.workspace_project_directory_label, projectName)
        }

        reference == null || (sessionId != null && source?.ownerSessionId == sessionId) -> {
            stringResource(R.string.workspace_session_directory)
        }

        else -> {
            source?.displayName ?: stringResource(R.string.chat_directory)
        }
    }
