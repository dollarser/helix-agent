package com.hilex.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.core.storage.PreviewDatabaseResetRequired
import com.hilex.ui.shared.HelixTheme
import com.hilex.ui.shared.R as SharedR

/** Draw a first frame without reading any service or storage-backed preferences. */
@Composable
@Suppress("FunctionName")
internal fun AppStartupScreen(
    state: AppStartupState,
    onConfirmReset: (PreviewDatabaseResetRequired) -> Unit,
    onExit: () -> Unit,
    onRecheck: () -> Unit = {},
    clearAppData: () -> Boolean =
        LocalContext.current.let { context ->
            { context.getSystemService(android.app.ActivityManager::class.java)?.clearApplicationUserData() == true }
        },
) {
    HelixTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp)
                    .testTag("app-startup"),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                StartupStateContent(state, onConfirmReset, onExit, onRecheck)
                if (state is AppStartupState.ResetRequired) {
                    androidx.compose.runtime.key(state) { ClearAppDataAction(clearAppData) }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun StartupStateContent(
    state: AppStartupState,
    onConfirmReset: (PreviewDatabaseResetRequired) -> Unit,
    onExit: () -> Unit,
    onRecheck: () -> Unit,
) {
    when (state) {
        is AppStartupState.ResetRequired -> {
            Text(stringResource(R.string.preview_reset_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.preview_reset_message))
            if (state.failed) Text(stringResource(R.string.preview_reset_incomplete))
            Button(onClick = { onConfirmReset(state.request) }, modifier = Modifier.testTag("preview-reset-confirm")) {
                Text(stringResource(R.string.preview_reset_confirm))
            }
            TextButton(onClick = onRecheck) { Text(stringResource(R.string.preview_reset_recheck)) }
            TextButton(onClick = onExit, modifier = Modifier.testTag("preview-reset-cancel")) {
                Text(stringResource(R.string.preview_reset_cancel))
            }
        }

        AppStartupState.Failed -> {
            Text(stringResource(R.string.app_start_failed))
            TextButton(onClick = onRecheck) { Text(stringResource(SharedR.string.chat_retry)) }
            TextButton(onClick = onExit) { Text(stringResource(R.string.preview_start_exit)) }
        }

        AppStartupState.RestoreFailed -> {
            Text(stringResource(R.string.app_backup_restart_required))
            TextButton(onClick = onExit) { Text(stringResource(R.string.preview_start_exit)) }
        }

        AppStartupState.Loading, AppStartupState.Initializing, AppStartupState.Ready -> {
            CircularProgressIndicator()
            Text(stringResource(R.string.app_starting))
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ClearAppDataAction(clearAppData: () -> Boolean) {
    var confirming by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf<Boolean?>(null) }
    TextButton(
        onClick = { confirming = true },
        enabled = accepted != true,
        modifier = Modifier.testTag("startup-clear-data"),
    ) { Text(stringResource(R.string.startup_clear_data)) }
    accepted?.let { Text(stringResource(if (it) R.string.startup_clear_requested else R.string.startup_clear_refused)) }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text(stringResource(R.string.startup_clear_title)) },
            text = { Text(stringResource(R.string.startup_clear_scope)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (confirming) {
                            confirming = false
                            accepted =
                                try {
                                    clearAppData()
                                } catch (_: SecurityException) {
                                    false
                                }
                        }
                    },
                    modifier =
                        Modifier.testTag(
                            "startup-clear-confirm",
                        ),
                ) { Text(stringResource(R.string.startup_clear_data)) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }, modifier = Modifier.testTag("startup-clear-cancel")) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}
