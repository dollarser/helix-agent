package com.hilex.app.knowledge

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.core.storage.knowledge.KnowledgeStore

/** Explicit recovery; dismissing the dialog does not publish, delete or overwrite anything. */
@Composable
@Suppress("FunctionName")
internal fun KnowledgePendingSaves(
    entries: List<KnowledgeStore.PendingSave>,
    failed: Boolean,
    busy: Boolean,
    onRecover: (KnowledgeStore.PendingSave) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        modifier = Modifier.testTag("knowledge-pending-dialog"),
        title = { Text(stringResource(R.string.knowledge_pending_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                entries.forEach { entry ->
                    val action =
                        when (entry) {
                            is KnowledgeStore.PendingSave.Recoverable -> {
                                Text(entry.title)
                                Text(entry.body.take(400))
                                R.string.knowledge_pending_recover
                            }

                            is KnowledgeStore.PendingSave.Conflict -> {
                                val date =
                                    java.text.DateFormat.getDateTimeInstance().format(
                                        java.util.Date(entry.recordedAt),
                                    )
                                if (entry.missing) {
                                    Text(stringResource(R.string.knowledge_pending_missing, date))
                                    R.string.knowledge_pending_acknowledge
                                } else {
                                    Text(stringResource(R.string.knowledge_pending_changed, date))
                                    R.string.knowledge_pending_recheck
                                }
                            }
                        }
                    TextButton(
                        { onRecover(entry) },
                        enabled = !busy,
                        modifier = Modifier.testTag("knowledge-recover-save"),
                    ) {
                        Text(stringResource(action))
                    }
                }
                if (failed) Text(stringResource(R.string.knowledge_storage_unavailable))
            }
        },
        confirmButton = {
            TextButton(
                onDismiss,
                enabled = !busy,
                modifier = Modifier.testTag("knowledge-pending-close"),
            ) { Text(stringResource(R.string.knowledge_pending_close)) }
        },
    )
}
