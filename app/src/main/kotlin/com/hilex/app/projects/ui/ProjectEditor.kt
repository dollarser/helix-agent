package com.hilex.app.projects.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.projects.ProjectService
import com.hilex.app.ui.ScopedPathText
import com.hilex.core.storage.entity.ProjectEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.indicatedVerticalScroll
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod", "LongParameterList")
internal fun ProjectEditor(
    service: ProjectService,
    files: FileManagerService,
    parent: ProjectParentDirectory,
    project: ProjectEntity,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(project.name) }
    var description by rememberSaveable { mutableStateOf(project.description) }
    var instructions by rememberSaveable { mutableStateOf(project.instructions) }
    var directory by rememberSaveable {
        mutableStateOf(FileScopePath(project.workspaceId, project.relativePath).toModelReference())
    }
    var selecting by rememberSaveable { mutableStateOf(false) }
    val actions = rememberProjectActions()
    val access =
        rememberProjectAccess(parent, actions) {
            onSaved(service.save(project, name, description, instructions, directory))
        }
    AlertDialog(
        onDismissRequest = { if (!actions.busy) onDismiss() },
        title = { Text(stringResource(R.string.project_settings)) },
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
                )
                OutlinedTextField(instructions, {
                    instructions = it
                }, label = {
                    Text(
                        stringResource(R.string.project_instructions),
                    )
                }, modifier = Modifier.testTag("project-instructions"), maxLines = 6)
                Text(stringResource(R.string.project_instructions_hint))
                ScopedPathText(directory)
                TextButton(
                    { selecting = true },
                    enabled = !actions.busy,
                ) { Text(stringResource(R.string.workspace_change_directory)) }
                Text(stringResource(R.string.project_directory_hint))
                actions.error?.let { Text(stringResource(it)) }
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
    if (selecting) {
        ProjectFolderPicker(files, parent, false, directory, onDismiss = { selecting = false }) { reference, _, _ ->
            directory = reference
            selecting = false
        }
    }
}
