package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticReportService
import com.hilex.ui.shared.indicatedVerticalScroll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch

@Composable
@Suppress("FunctionName")
internal fun AppLogSearchDialog(
    service: DiagnosticReportService,
    onDismiss: () -> Unit,
) {
    AppLogSearchDialog(remember(service) { service.appLogs() }, onDismiss)
}

@Composable
@Suppress("FunctionName", "LongMethod")
internal fun AppLogSearchDialog(
    logs: Flow<List<String>>,
    onDismiss: () -> Unit,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var attempt by remember { mutableIntStateOf(0) }
    var lines by remember { mutableStateOf<List<String>?>(null) }
    var query by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(logs, lifecycle, attempt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            failed = false
            try {
                logs.catch { failed = true }.collect { lines = it }
            } finally {
                lines = null
            }
        }
    }
    val matches =
        remember(lines, query) {
            lines
                .orEmpty()
                .asReversed()
                .asSequence()
                .filter {
                    it.contains(
                        query,
                        ignoreCase = true,
                    )
                }.take(100)
                .joinToString("\n")
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.app_log_search)) },
        text = {
            Column(Modifier.indicatedVerticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.app_log_scope))
                OutlinedTextField(
                    query,
                    { query = it.take(256) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.audit_search_label)) },
                )
                if (failed) Text(stringResource(R.string.app_log_failed))
                if (showLocalLoading(lines == null && !failed, logs, lifecycle, attempt)) {
                    Text(stringResource(R.string.command_output_loading))
                }
                if (lines != null) {
                    Text(stringResource(R.string.app_log_limit))
                    SelectionContainer { Text(matches.ifEmpty { "—" }) }
                }
            }
        },
        dismissButton = { if (failed) TextButton({ attempt++ }) { Text(stringResource(R.string.app_log_retry)) } },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.command_detail_back)) } },
    )
}
