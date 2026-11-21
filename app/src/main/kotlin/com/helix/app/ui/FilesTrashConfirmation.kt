package com.helix.app.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.helix.app.R
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun ConfirmTrashDeletion(
    state: FilesScreenState,
    actions: FilesScreenActions,
    request: TrashDeletion,
) {
    val title = if (request.emptyAll) R.string.files_empty_trash_title else R.string.files_purge_button
    val message =
        if (request.emptyAll) {
            actions.str(R.string.files_empty_trash_confirm, request.entries.size)
        } else {
            actions.str(R.string.files_purge_entry_confirm, request.entries.single().originalRelativePath)
        }
    val dismiss = { state.trashDeletion = null }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(actions.str(title)) },
        text = { Text(message, Modifier.testTag("files-trash-confirm-message")) },
        confirmButton = {
            TextButton(
                actions::confirmTrashDeletion,
                modifier = Modifier.testTag("files-trash-confirm"),
            ) { Text(actions.str(R.string.files_purge_button)) }
        },
        dismissButton = {
            TextButton(dismiss, modifier = Modifier.testTag("files-trash-cancel")) {
                Text(actions.str(SharedR.string.common_cancel))
            }
        },
    )
}
