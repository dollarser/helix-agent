package com.helix.app.knowledge

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.helix.app.R
import com.helix.app.files.SharedStorageAccess
import com.helix.app.ui.WorkspaceTreePicker
import com.helix.app.ui.rememberWorkspaceStoragePermission
import com.helix.core.storage.content.DocumentReadAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Neither a reusable location nor a fresh OS grant is consent to import its contents. */
@Composable
@Suppress("LongMethod", "TooGenericExceptionCaught")
internal fun knowledgeRestoreAction(service: KnowledgeService): (otherFolder: Boolean) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var source by remember { mutableStateOf<DocumentReadAccess?>(null) }
    var label by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Int?>(null) }

    fun runAction(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                action()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: SecurityException) {
                result = R.string.knowledge_restore_access_failed
            } catch (_: Exception) {
                result = R.string.knowledge_restore_failed
            } finally {
                busy = false
            }
        }
    }

    val requestStorage =
        rememberWorkspaceStoragePermission {
            runAction {
                label = "Documents/Helix/library"
                source = service.publicRestoreSource()
                if (source == null) result = R.string.knowledge_restore_access_failed
            }
        }
    val otherPicker =
        rememberLauncherForActivityResult(WorkspaceTreePicker()) { selection ->
            if (selection != null) {
                runAction {
                    val uri = requireNotNull(selection.data)
                    label = context.getString(R.string.knowledge_restore_selected_folder)
                    source = LibraryRestoreTree(context.contentResolver, uri, selection.flags)
                }
            }
        }
    if (source != null || result != null) {
        val close = {
            source = null
            result = null
        }
        RestoreConfirmation(label, busy, result, close) {
            val selected = requireNotNull(source)
            runAction {
                service.restoreBackup(selected)
                result = R.string.knowledge_restore_complete
            }
        }
    }
    return { otherFolder ->
        source = null
        result = null
        if (otherFolder) {
            otherPicker.launch(null)
        } else {
            runAction {
                label = "Documents/Helix/library"
                source = service.publicRestoreSource()
                if (source == null) {
                    if (SharedStorageAccess(
                            context,
                        ).isGranted()
                    ) {
                        result = R.string.knowledge_restore_access_failed
                    } else {
                        requestStorage()
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun RestoreConfirmation(
    label: String,
    busy: Boolean,
    result: Int?,
    close: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        modifier = Modifier.testTag("knowledge-restore-dialog"),
        title = { Text(stringResource(R.string.knowledge_restore_library)) },
        text = {
            Text(
                when {
                    result != null -> stringResource(result)
                    busy -> stringResource(R.string.knowledge_restore_busy)
                    else -> stringResource(R.string.knowledge_restore_description, label)
                },
            )
        },
        confirmButton = {
            if (result == null) {
                TextButton(confirm, enabled = !busy, modifier = Modifier.testTag("knowledge-restore-confirm")) {
                    Text(stringResource(R.string.knowledge_restore_confirm))
                }
            }
        },
        dismissButton = {
            TextButton(close, enabled = !busy, modifier = Modifier.testTag("knowledge-restore-close")) {
                Text(stringResource(R.string.knowledge_close))
            }
        },
    )
}
