package com.hilex.app.projects.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.memory.MemoryService
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.projects.ProjectService
import com.hilex.app.ui.MemoryDialog
import com.hilex.app.ui.ScopedPathText
import com.hilex.core.storage.entity.ProjectEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod", "LongParameterList")
internal fun ProjectEditor(
    service: ProjectService,
    files: FileManagerService,
    parent: ProjectParentDirectory,
    project: ProjectEntity,
    memory: MemoryService?,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable(project.id) { mutableStateOf(project.name) }
    var description by rememberSaveable(project.id) { mutableStateOf(project.description) }
    var instructions by rememberSaveable(project.id) { mutableStateOf(project.instructions) }
    var directory by rememberSaveable(project.id) {
        mutableStateOf(FileScopePath(project.workspaceId, project.relativePath).toModelReference())
    }
    var selecting by rememberSaveable(project.id) { mutableStateOf(false) }
    var memoryOpen by rememberSaveable(project.id) { mutableStateOf(false) }
    var deleting by rememberSaveable(project.id) { mutableStateOf(false) }
    val actions = rememberProjectActions()
    val access =
        rememberProjectAccess(parent, actions) {
            service.save(project, name, description, instructions, directory)
            onDismiss()
        }
    AlertDialog(
        onDismissRequest = { if (!actions.busy) onDismiss() },
        title = {
            Column {
                Text(stringResource(R.string.project_settings))
                actions.error?.let {
                    Text(
                        stringResource(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 480.dp).indicatedVerticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(name, {
                    name = it
                }, label = {
                    Text(stringResource(R.string.project_name))
                }, singleLine = true, modifier = Modifier.testTag("project-name"))
                OutlinedTextField(
                    description,
                    { description = it },
                    label = { Text(stringResource(R.string.project_description)) },
                    maxLines = 4,
                    modifier = Modifier.testTag("project-description"),
                )
                OutlinedTextField(instructions, {
                    instructions = it
                }, label = {
                    Text(
                        stringResource(R.string.project_instructions),
                    )
                }, modifier = Modifier.testTag("project-instructions"), maxLines = 6)
                Text(stringResource(R.string.project_instructions_hint))
                ProjectDirectoryLocation(parent, directory)
                TextButton(
                    { selecting = true },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("project-directory"),
                ) { Text(stringResource(R.string.workspace_change_directory)) }
                Text(stringResource(R.string.project_directory_hint))
                if (memory != null) {
                    TextButton(
                        { memoryOpen = true },
                        enabled = !actions.busy,
                        modifier = Modifier.testTag("project-memory"),
                    ) {
                        Text(stringResource(R.string.memory_title))
                    }
                }
                TextButton(
                    { deleting = true },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("project-delete"),
                ) {
                    Text(stringResource(R.string.project_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                { actions.run { access("save", directory, false) } },
                enabled =
                    !actions.busy && name.isNotBlank() && name.length <= 120 &&
                        description.length <= 2_000 && instructions.length <= 16_000,
                modifier = Modifier.testTag("project-save"),
            ) { Text(stringResource(ConversationR.string.chat_save_details)) }
        },
        dismissButton = {
            TextButton(
                onDismiss,
                enabled = !actions.busy,
            ) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
    if (memoryOpen && memory != null) {
        MemoryDialog(memory, sessionId = null, projectId = project.id) { memoryOpen = false }
    }
    if (deleting) {
        ProjectDeleteConfirmation(
            onDismiss = { deleting = false },
            onDelete = {
                service.delete(project)
                onDismiss()
            },
        )
    }
    if (selecting) {
        ProjectFolderPicker(files, parent, false, directory, onDismiss = { selecting = false }) { reference, _, _ ->
            directory = reference
            selecting = false
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ProjectDeleteConfirmation(
    onDismiss: () -> Unit,
    onDelete: suspend () -> Unit,
) {
    val actions = rememberProjectActions()
    AlertDialog(
        onDismissRequest = { if (!actions.busy) onDismiss() },
        title = { Text(stringResource(R.string.project_delete)) },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.project_delete_hint))
                actions.error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                { actions.run(onDelete) },
                enabled = !actions.busy,
                modifier = Modifier.testTag("project-delete-confirm"),
            ) { Text(stringResource(R.string.project_delete)) }
        },
        dismissButton = {
            TextButton(onDismiss, enabled = !actions.busy) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}

@Composable
@Suppress("FunctionName")
internal fun ProjectDirectoryLocation(
    parent: ProjectParentDirectory,
    reference: String,
    label: String? = null,
) {
    key(reference) {
        val location by produceState<com.hilex.app.projects.ProjectDirectoryDisplay?>(null, parent) {
            value = withContext(Dispatchers.IO) { parent.displayDirectory(reference) }
        }
        val display = location
        ScopedPathText(
            reference,
            fullLabel = label ?: display?.label?.let { it.substringAfterLast('/').ifEmpty { it } },
            detailsText = display?.location,
        )
    }
}
