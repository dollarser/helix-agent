package com.hilex.app.projects.ui

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.helix.core.workspace.FileScopePath
import com.helix.ui.shared.indicatedVerticalScroll
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.app.projects.ProjectCreationResult
import com.hilex.app.projects.ProjectDirectoryConfirmation
import com.hilex.app.projects.ProjectDirectoryTarget
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.projects.ProjectService
import com.hilex.app.projects.projectFolderName
import com.hilex.app.ui.ScopedPathText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod", "LongParameterList", "CyclomaticComplexMethod", "CognitiveComplexMethod")
internal fun ProjectCreateDialog(
    service: ProjectService,
    files: FileManagerService,
    parentDirectory: ProjectParentDirectory,
    onDismiss: () -> Unit,
    existingAction: Int,
    onExisting: (String) -> Unit,
    onCreated: (String) -> Unit,
    onArchived: (String) -> Unit = onExisting,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var customName by rememberSaveable { mutableStateOf(false) }
    var directory by rememberSaveable { mutableStateOf<String?>(null) }
    var sourceName by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var choosing by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by rememberSaveable { mutableStateOf(0) }
    var defaultReference by rememberSaveable { mutableStateOf<String?>(null) }
    var parentLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<ProjectCreationResult?>(null) }
    val actions = rememberProjectActions()
    val context = LocalContext.current
    val resources = LocalResources.current
    LaunchedEffect(parentDirectory, revision) {
        val (reference, label) =
            withContext(Dispatchers.IO) {
                parentDirectory.defaultReference() to parentDirectory.defaultLabel()
            }
        defaultReference = reference
        parentLabel = label
    }

    fun select(
        reference: String,
        source: String?,
        label: String?,
    ) {
        directory = reference
        sourceName = source
        selectedLabel = label
        if (!customName) {
            name =
                FileScopePath
                    .fromModelReference(
                        reference,
                    ).relativePath
                    .substringAfterLast('/')
                    .ifEmpty { source.orEmpty() }
        }
        choosing = null
    }
    val selected = directory
    val folder = projectFolderName(name)

    suspend fun submit(
        expected: String,
        confirmation: ProjectDirectoryConfirmation?,
    ) {
        val target =
            if (selected != null) {
                ProjectDirectoryTarget.Existing(selected)
            } else {
                val parent = withContext(Dispatchers.IO) { parentDirectory.prepare(expected) }
                ProjectDirectoryTarget.UnderParent(parent.reference)
            }
        result = null
        when (val outcome = service.create(name, target, confirmation)) {
            is ProjectCreationResult.Created -> {
                val location =
                    if (selected == null) {
                        listOfNotNull(parentLabel, folder).joinToString(" / ")
                    } else {
                        selectedLabel ?: listOfNotNull(
                            sourceName,
                            FileScopePath.fromModelReference(selected).relativePath.takeIf(String::isNotEmpty),
                        ).joinToString(" / ")
                    }
                Toast
                    .makeText(
                        context,
                        resources.getString(
                            R.string.project_created_at,
                            location.ifEmpty {
                                outcome.reference
                            },
                        ),
                        Toast.LENGTH_LONG,
                    ).show()
                onCreated(outcome.projectId)
            }

            else -> {
                result = outcome
            }
        }
    }
    val access =
        rememberProjectAccess(parentDirectory, actions) { expected ->
            val confirmation = (result as? ProjectCreationResult.NeedsConfirmation)?.confirmation
            if (confirming) checkNotNull(confirmation)
            submit(expected, confirmation)
        }
    val mode = choosing
    if (mode != null) {
        ProjectFolderPicker(
            files,
            parentDirectory,
            mode == "default",
            if (mode == "existing") selected else null,
            onDismiss = { choosing = null },
        ) { reference, source, fullLabel ->
            if (mode == "default") {
                defaultReference = null
                revision++
                directory = null
                sourceName = null
                choosing = null
            } else {
                select(reference, source, fullLabel)
            }
        }
        return
    }
    val decision = result
    if (decision != null) {
        ProjectCreationDecision(
            decision,
            listOfNotNull(parentLabel, folder).joinToString(" / "),
            existingAction,
            onArchived,
            onExisting,
            actions,
            back = {
                result = null
                confirming = false
            },
            confirm = {
                confirming = true
                actions.run {
                    val expected =
                        selected ?: requireNotNull(defaultReference)
                    access(expected, expected, selected == null)
                }
            },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!actions.busy) onDismiss() },
        title = { Text(stringResource(R.string.project_create)) },
        text = {
            Column(
                Modifier.indicatedVerticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    name,
                    {
                        name = it
                        customName = it.isNotBlank()
                    },
                    enabled = !actions.busy,
                    singleLine = true,
                    label = { Text(stringResource(R.string.project_name)) },
                    modifier = Modifier.testTag("project-name"),
                )
                when {
                    selected != null -> {
                        ScopedPathText(selected, sourceName, selectedLabel)
                    }

                    parentLabel != null -> {
                        Text(
                            stringResource(
                                R.string.project_target_location,
                                listOfNotNull(parentLabel, folder).joinToString(" / "),
                            ),
                        )
                        if (name.isNotBlank() && folder == null) {
                            Text(stringResource(R.string.project_invalid_folder_name))
                        }
                    }

                    else -> {
                        Unit
                    }
                }
                if (selected != null) {
                    TextButton({
                        directory = null
                        sourceName = null
                    }, enabled = !actions.busy, modifier = Modifier.testTag("project-use-default")) {
                        Text(stringResource(R.string.project_use_default_parent))
                    }
                } else {
                    TextButton(
                        { choosing = "default" },
                        enabled = !actions.busy,
                        modifier = Modifier.testTag("project-choose-parent"),
                    ) {
                        Text(stringResource(R.string.project_change_parent))
                    }
                }
                TextButton(
                    { choosing = "existing" },
                    enabled = !actions.busy,
                    modifier = Modifier.testTag("project-choose-folder"),
                ) {
                    Text(stringResource(R.string.project_choose_existing_folder))
                }
                actions.directoryError?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            TextButton(
                {
                    confirming = false
                    actions.run {
                        val expected =
                            selected ?: requireNotNull(defaultReference)
                        access(expected, expected, selected == null)
                    }
                },
                enabled =
                    !actions.busy && name.isNotBlank() && name.length <= 120 &&
                        (selected != null || (defaultReference != null && folder != null)),
                modifier = Modifier.testTag("project-save"),
            ) { Text(stringResource(R.string.project_create)) }
        },
        dismissButton = {
            TextButton(onDismiss, enabled = !actions.busy) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}

@Composable
@Suppress("FunctionName", "LongParameterList")
private fun ProjectDecisionDialog(
    title: Int,
    action: Int,
    tag: String,
    actions: ProjectActions,
    back: () -> Unit,
    proceed: () -> Unit,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!actions.busy) back() },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                content()
                actions.directoryError?.let { Text(stringResource(it)) }
            }
        },
        confirmButton = {
            TextButton(
                proceed,
                enabled = !actions.busy,
                modifier = Modifier.testTag(tag),
            ) { Text(stringResource(action)) }
        },
        dismissButton = {
            TextButton(
                back,
                enabled = !actions.busy,
            ) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}

@Composable
@Suppress("FunctionName", "LongParameterList")
private fun ProjectCreationDecision(
    decision: ProjectCreationResult,
    label: String?,
    existingAction: Int,
    onArchived: (String) -> Unit,
    onExisting: (String) -> Unit,
    actions: ProjectActions,
    back: () -> Unit,
    confirm: (ProjectDirectoryConfirmation) -> Unit,
) {
    when (decision) {
        is ProjectCreationResult.NeedsConfirmation -> {
            ProjectDecisionDialog(
                R.string.project_folder_exists,
                R.string.project_confirm_existing_folder,
                "project-confirm-folder",
                actions = actions,
                back = back,
                proceed = { confirm(decision.confirmation) },
            ) {
                ScopedPathText(decision.confirmation.reference, fullLabel = label)
                Text(stringResource(R.string.project_use_contents))
            }
        }

        is ProjectCreationResult.Matched -> {
            val project = decision.project
            val archived = project.archivedAt != null
            ProjectDecisionDialog(
                R.string.project_already_exists,
                if (archived) R.string.project_open else existingAction,
                "project-use-existing",
                actions = actions,
                back = back,
                proceed = { (if (archived) onArchived else onExisting)(project.id) },
            ) {
                Text(
                    stringResource(
                        if (archived) R.string.project_archived_match else R.string.project_existing_match,
                        project.name,
                    ),
                )
            }
        }

        is ProjectCreationResult.Created -> {
            Unit
        }
    }
}
