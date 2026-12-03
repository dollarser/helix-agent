package com.hilex.app.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun FilesOverwriteConfirmation(
    request: OverwriteConfirmation,
    dismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.files_confirm_overwrite_title, request.paths.size)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp)) {
                items(request.paths) { path -> Text(path) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    dismiss()
                    request.execute()
                },
                modifier = Modifier.testTag("files-overwrite-confirm"),
            ) { Text(stringResource(R.string.files_overwrite)) }
        },
        dismissButton = {
            TextButton(dismiss, modifier = Modifier.testTag("files-overwrite-cancel")) {
                Text(stringResource(SharedR.string.common_cancel))
            }
        },
        modifier = Modifier.testTag("files-overwrite-dialog"),
    )
}
