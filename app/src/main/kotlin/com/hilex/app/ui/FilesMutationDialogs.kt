package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.files.ConflictPolicy
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod")
internal fun FilesMutationDialogs(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    with(actions) {
        with(state) {
            copyToHelixTarget?.let { source ->
                ConfirmCopyToHelix(
                    actions,
                    currentSource.displayName + " / " + source.relativePath,
                    onDismiss = { copyToHelixTarget = null },
                )
            }
            overwriteConfirmation?.let { request ->
                FilesOverwriteConfirmation(request) { overwriteConfirmation = null }
            }
            trashDeletion?.let { request ->
                ConfirmTrashDeletion(state, actions, request)
            }
            permanentDelete?.let { paths ->
                AlertDialog(
                    onDismissRequest = { permanentDelete = null },
                    title = { Text(str(R.string.files_permanent_delete_title)) },
                    text = { Text(str(R.string.files_permanent_delete_message, paths.size)) },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                permanentDelete = null
                                startTrash(paths)
                            },
                            modifier = Modifier.testTag("files-permanent-delete-confirm"),
                        ) { Text(str(R.string.files_delete)) }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { permanentDelete = null },
                        ) { Text(str(SharedR.string.common_cancel)) }
                    },
                )
            }

            renameTarget?.let { target ->
                // Start empty: the user types the new name fresh (the label hints at it) rather than editing
                // a pre-filled name, which keeps the entry unambiguous.
                var newName by remember(target.relativePath) { mutableStateOf("") }
                val renameFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { renameFocus.requestFocus() }
                AlertDialog(
                    onDismissRequest = { renameTarget = null },
                    title = { Text(str(R.string.files_rename)) },
                    text = {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text(str(R.string.files_new_name)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            modifier = Modifier.focusRequester(renameFocus).testTag("files-rename-field"),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val chosen = newName.trim()
                                if (chosen.isEmpty()) {
                                    status = str(R.string.files_name_required)
                                    renameTarget = null
                                } else {
                                    val dir = target.relativePath.substringBeforeLast('/', "")
                                    val dstRel = if (dir.isEmpty()) chosen else "$dir/$chosen"
                                    renameTarget = null
                                    openFile = null
                                    doRename(target.relativePath, dstRel, overwrite = false)
                                }
                            },
                            modifier = Modifier.testTag("files-rename-confirm"),
                        ) {
                            Text(str(R.string.files_confirm))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { renameTarget = null },
                            modifier = Modifier.testTag("files-rename-cancel"),
                        ) {
                            Text(str(SharedR.string.common_cancel))
                        }
                    },
                    modifier = Modifier.testTag("files-rename-dialog"),
                )
            }

            copyMove?.let { target ->
                FilesDestinationDialog(state, actions, target)
            }

            if (newFolderOpen) {
                var folderName by remember { mutableStateOf("") }
                val newFolderFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { newFolderFocus.requestFocus() }
                AlertDialog(
                    onDismissRequest = { newFolderOpen = false },
                    title = { Text(str(R.string.files_new_folder_title)) },
                    text = {
                        OutlinedTextField(
                            value = folderName,
                            onValueChange = { folderName = it },
                            label = { Text(str(R.string.files_folder_name_field)) },
                            singleLine = true,
                            modifier = Modifier.focusRequester(newFolderFocus).testTag("files-newfolder-field"),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val name = folderName.trim()
                                newFolderOpen = false
                                if (name.isEmpty()) {
                                    status = str(R.string.files_name_required)
                                    return@TextButton
                                }
                                createDirectory(name)
                            },
                            modifier = Modifier.testTag("files-newfolder-confirm"),
                        ) {
                            Text(str(R.string.files_create))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { newFolderOpen = false },
                            modifier = Modifier.testTag("files-newfolder-cancel"),
                        ) {
                            Text(str(SharedR.string.common_cancel))
                        }
                    },
                    modifier = Modifier.testTag("files-newfolder-dialog"),
                )
            }

            if (newFileOpen) {
                var fileName by remember { mutableStateOf("") }
                val newFileFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { newFileFocus.requestFocus() }
                AlertDialog(
                    onDismissRequest = { newFileOpen = false },
                    title = { Text(str(R.string.files_new_file)) },
                    text = {
                        OutlinedTextField(
                            value = fileName,
                            onValueChange = { fileName = it },
                            label = { Text(str(R.string.files_new_name)) },
                            singleLine = true,
                            modifier = Modifier.focusRequester(newFileFocus).testTag("files-newfile-field"),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val name = fileName.trim()
                                newFileOpen = false
                                if (name.isEmpty()) {
                                    status = str(R.string.files_name_required)
                                    return@TextButton
                                }
                                createFile(name)
                            },
                            modifier = Modifier.testTag("files-newfile-confirm"),
                        ) {
                            Text(str(R.string.files_create))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { newFileOpen = false },
                            modifier = Modifier.testTag("files-newfile-cancel"),
                        ) {
                            Text(str(SharedR.string.common_cancel))
                        }
                    },
                    modifier = Modifier.testTag("files-newfile-dialog"),
                )
            }

            conflictTarget?.let { (srcRel, dstRel) ->
                AlertDialog(
                    onDismissRequest = { conflictTarget = null },
                    title = { Text(str(R.string.files_conflict_title)) },
                    text = {
                        Text(
                            str(
                                R.string.files_conflict_message,
                                dstRel.substringAfterLast('/'),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val suggested = suggestedName
                                conflictTarget = null
                                if (suggested != null) doRename(srcRel, suggested, overwrite = false)
                            },
                            modifier = Modifier.testTag("files-conflict-rename"),
                        ) {
                            Text(str(R.string.files_rename))
                        }
                    },
                    dismissButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(
                                onClick = {
                                    conflictTarget = null
                                    doRename(srcRel, dstRel, overwrite = true)
                                },
                                modifier = Modifier.testTag("files-conflict-overwrite"),
                            ) {
                                Text(str(R.string.files_overwrite))
                            }
                            TextButton(
                                onClick = {
                                    conflictTarget = null
                                    status = str(R.string.files_skipped_status)
                                },
                                modifier = Modifier.testTag("files-conflict-skip"),
                            ) {
                                Text(str(R.string.files_skip))
                            }
                        }
                    },
                    modifier = Modifier.testTag("files-conflict-dialog"),
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ConfirmCopyToHelix(
    actions: FilesScreenActions,
    sourceLabel: String,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(actions.str(R.string.files_copy_to_helix)) },
        text = { Text(actions.str(R.string.files_copy_to_helix_confirm_message, sourceLabel)) },
        confirmButton = {
            TextButton(
                actions::confirmCopyToHelix,
                modifier = Modifier.testTag("files-copy-to-helix-confirm"),
            ) { Text(actions.str(ConversationR.string.files_copy)) }
        },
        dismissButton = {
            TextButton(onDismiss, modifier = Modifier.testTag("files-copy-to-helix-cancel")) {
                Text(actions.str(SharedR.string.common_cancel))
            }
        },
        modifier = Modifier.testTag("files-copy-to-helix-dialog"),
    )
}
