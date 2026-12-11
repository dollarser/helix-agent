package com.hilex.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.app.files.FileManagerService.FileEntry
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

internal data class FileEntryAction(
    val label: Int,
    val tag: String,
    val invoke: () -> Unit,
)

internal fun FilesScreenActions.entryActions(entry: FileEntry): List<FileEntryAction> =
    buildList {
        if (state.batchBusy || state.selected.isNotEmpty()) return@buildList
        val paths = listOf(entry.relativePath)
        if (state.canMutate) {
            add(FileEntryAction(R.string.files_rename, "files-entry-rename") { state.renameTarget = entry })
        }
        if (transferDestinations().isNotEmpty()) {
            val copyTag = if (entry.isDirectory) "files-copy-folder" else "files-entry-copy"
            add(
                FileEntryAction(ConversationR.string.files_copy, copyTag) {
                    state.copyMove =
                        CopyMoveTarget(move = false, paths)
                },
            )
        }
        if (state.canMutate) {
            add(
                FileEntryAction(R.string.files_move, "files-entry-move") {
                    state.copyMove = CopyMoveTarget(move = true, paths)
                },
            )
            add(FileEntryAction(R.string.files_delete, "files-entry-delete") { requestDelete(paths) })
        }
        val localFolder = entry.isDirectory && state.selectedScopeId == state.localScopeId
        if (!localFolder && canCopyToHelix(entry.relativePath)) {
            add(
                FileEntryAction(R.string.files_copy_to_helix, "files-copy-to-helix") {
                    requestCopyToHelix(entry.relativePath)
                },
            )
        }
        if (state.canMutate) {
            add(
                FileEntryAction(R.string.files_multi_select, "files-entry-select") { toggleSelect(entry) },
            )
        }
    }

@Composable
@Suppress("FunctionName")
internal fun FileEntryMenu(
    name: String,
    expanded: Boolean,
    setExpanded: (Boolean) -> Unit,
    items: List<FileEntryAction>,
) {
    Box {
        FileIconButton(SharedR.drawable.ic_chat_more, R.string.files_controls, "files-entry-actions-$name") {
            setExpanded(true)
        }
        DropdownMenu(expanded, { setExpanded(false) }) {
            items.forEach { action ->
                DropdownMenuItem(
                    text = { Text(stringResource(action.label)) },
                    onClick = {
                        setExpanded(false)
                        action.invoke()
                    },
                    modifier = Modifier.testTag(action.tag),
                )
            }
        }
    }
}
