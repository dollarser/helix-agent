package com.hilex.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.core.storage.AuxiliaryPreviewDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Composable
@Suppress("FunctionName")
internal fun AuxiliaryPreviewContent(
    maintenance: AuxiliaryPreviewMaintenance,
    reminders: @Composable (Boolean) -> Unit,
    schedules: @Composable (() -> Unit) -> Unit,
) {
    val issues by maintenance.issues.collectAsStateWithLifecycle()
    if (issues.isEmpty()) {
        reminders(true)
        return
    }
    var showSchedules by remember { mutableStateOf(false) }
    val schedulesAvailable = AuxiliaryPreviewDatabase.SCHEDULES !in issues
    if (showSchedules && schedulesAvailable) {
        schedules { showSchedules = false }
        return
    }
    Column {
        issues.forEach { (database, issue) ->
            key(database, issue) { AuxiliaryRepairAction(maintenance, database, issue) }
        }
        if (AuxiliaryPreviewDatabase.REMINDERS !in issues) {
            reminders(schedulesAvailable)
        } else if (schedulesAvailable) {
            TextButton(onClick = { showSchedules = true }) { Text(stringResource(R.string.scheduled_title)) }
        }
    }
}

@Composable
@Suppress("FunctionName")
internal fun AuxiliaryRepairAction(
    maintenance: AuxiliaryPreviewMaintenance,
    database: AuxiliaryPreviewDatabase,
    issue: AuxiliaryPreviewMaintenance.Issue,
) {
    val label =
        stringResource(
            when (database) {
                AuxiliaryPreviewDatabase.REMINDERS -> R.string.aux_preview_reminders
                AuxiliaryPreviewDatabase.SCHEDULES -> R.string.aux_preview_schedules
            },
        )
    var confirming by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text(stringResource(R.string.aux_preview_unavailable, label, database.fileName))
        if (issue.resetFailed) Text(stringResource(R.string.preview_reset_incomplete))
        if (issue.request != null) {
            TextButton(onClick = { confirming = true }, modifier = Modifier.testTag("repair-${database.name}")) {
                Text(stringResource(R.string.aux_preview_rebuild, label))
            }
        } else {
            Text(stringResource(R.string.aux_preview_unreadable))
            TextButton(onClick = { scope.launch(Dispatchers.IO) { maintenance.refresh(database) } }) {
                Text(stringResource(R.string.preview_reset_recheck))
            }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.aux_preview_rebuild, label)) },
            text = { Text(stringResource(R.string.aux_preview_confirm, database.fileName)) },
            confirmButton = {
                Button(onClick = {
                    confirming = false
                    scope.launch(Dispatchers.IO) { maintenance.confirm(database, issue) }
                }, modifier = Modifier.testTag("aux-repair-confirm")) {
                    Text(stringResource(R.string.preview_reset_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }, modifier = Modifier.testTag("aux-repair-cancel")) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}
