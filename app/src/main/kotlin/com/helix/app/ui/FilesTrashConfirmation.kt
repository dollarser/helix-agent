package com.helix.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.helix.app.R
import com.helix.ui.shared.indicatedVerticalScroll
import com.helix.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun ConfirmTrashDeletion(
    state: FilesScreenState,
    actions: FilesScreenActions,
    request: TrashDeletion,
) {
    val retry = request == state.trashRetry
    val title = if (request.emptyAll && !retry) R.string.files_empty_trash_title else R.string.files_purge_button
    val message =
        if (retry && request.emptyAll) {
            actions.str(R.string.files_trash_retry_confirm, request.entries.size)
        } else if (request.emptyAll) {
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

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod")
internal fun FilesTrashPanel(
    state: FilesScreenState,
    actions: FilesScreenActions,
) {
    with(actions) {
        with(state) {
            Column(
                modifier = Modifier.fillMaxSize().indicatedVerticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(str(R.string.files_trash_title), style = MaterialTheme.typography.titleMedium)
                    TextButton(
                        onClick = { state.goBack() },
                        modifier = Modifier.testTag("files-trash-back"),
                    ) {
                        Text(str(R.string.files_back))
                    }
                    if (canMutate) {
                        TextButton(
                            onClick = { requestTrashDeletion() },
                            enabled =
                                trashPage != null && !batchBusy && !trashMutationBusy && !preparingTrashDeletion &&
                                    (
                                        trashPageIndex > 0 || trashPage?.hasNext == true ||
                                            trashPage?.entries?.isNotEmpty() == true
                                    ),
                            modifier = Modifier.testTag("files-trash-empty"),
                        ) {
                            Text(str(R.string.files_empty_trash))
                        }
                    }
                }
                val page = trashPage
                val error = loadError
                when {
                    error != null -> {
                        Text(error, Modifier.testTag("files-trash-error"))
                        TextButton(onClick = { reloadTick++ }) { Text(str(SharedR.string.chat_retry)) }
                    }

                    page == null || preparingTrashDeletion -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }

                    page.entries.isEmpty() && !page.hasNext && trashPageIndex == 0 -> {
                        Text(
                            str(R.string.files_trash_empty_state),
                            modifier = Modifier.testTag("files-trash-empty-state"),
                        )
                    }
                }
                trashRetry?.let { retry ->
                    TextButton(
                        onClick = { trashDeletion = retry },
                        enabled = canMutate && !trashMutationBusy && !batchBusy,
                        modifier = Modifier.testTag("files-trash-retry"),
                    ) { Text(str(R.string.files_trash_retry, retry.entries.size)) }
                }
                if (page != null) {
                    Row {
                        if (trashPageIndex > 0) {
                            TextButton(
                                onClick = { trashPageIndex-- },
                                modifier = Modifier.testTag("files-trash-previous"),
                            ) { Text(str(R.string.files_text_previous)) }
                        }
                        if (page.hasNext) {
                            TextButton(
                                onClick = { trashPageIndex++ },
                                modifier = Modifier.testTag("files-trash-next"),
                            ) { Text(str(R.string.files_text_next)) }
                        }
                    }
                    page.entries.forEach { entry ->
                        TrashRow(
                            entry,
                            canMutate && !trashMutationBusy && !batchBusy && !preparingTrashDeletion,
                            onRestore = { restoreTrashEntry(it) },
                            onPurge = { requestTrashDeletion(it) },
                        )
                    }
                }
            }
        }
    }
}
