package com.hilex.app.projects.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.hilex.app.files.FileManagerService
import com.hilex.app.projects.ProjectParentDirectory
import com.hilex.app.ui.WorkspaceDirectoryDialog
import com.hilex.app.ui.WorkspaceTreePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
@Suppress("FunctionName", "LongParameterList", "LongMethod")
internal fun ProjectFolderPicker(
    files: FileManagerService,
    parent: ProjectParentDirectory,
    saveLocation: Boolean,
    initialReference: String?,
    onDismiss: () -> Unit,
    onSelect: (reference: String, source: String?, fullLabel: String?) -> Unit,
) {
    val actions = rememberProjectActions()
    var start by rememberSaveable { mutableStateOf(initialReference) }
    var navigation by rememberSaveable { mutableStateOf(0) }
    val access =
        rememberProjectAccess(parent, actions) {
            start = withContext(Dispatchers.IO) { requireNotNull(parent.root(saveLocation)).reference }
            navigation++
        }
    val system =
        rememberLauncherForActivityResult(WorkspaceTreePicker()) { result ->
            if (result != null) {
                actions.run {
                    val selected =
                        withContext(Dispatchers.IO) {
                            if (saveLocation) parent.confirm(result) else parent.confirmExisting(result)
                        }
                    onSelect(selected.reference, selected.displayName, selected.label)
                }
            }
        }
    key(navigation) {
        WorkspaceDirectoryDialog(
            files,
            onDismiss,
            allowIndependent = false,
            initialReference = start,
            externalOnly = true,
            writableOnly = saveLocation,
            systemPicker = { actions.run { system.launch(withContext(Dispatchers.IO) { parent.pickerStart() }) } },
            helixRoot = {
                actions.run {
                    access(
                        "browse",
                        withContext(Dispatchers.IO) { parent.rootReference() },
                        saveLocation,
                    )
                }
            },
            pickerError = actions.directoryError,
            pickerBusy = actions.busy,
        ) { reference, source ->
            if (reference != null) {
                if (saveLocation) {
                    val location = withContext(Dispatchers.IO) { parent.choose(reference) }
                    onSelect(location.reference, location.displayName, location.label)
                } else {
                    val label = withContext(Dispatchers.IO) { parent.displayDirectory(reference)?.label }
                    onSelect(reference, source, label)
                }
            }
            reference != null
        }
    }
}
