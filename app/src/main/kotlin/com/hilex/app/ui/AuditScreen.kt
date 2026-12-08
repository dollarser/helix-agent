package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.approval.ApprovalUiMapper
import com.hilex.app.approval.AuditLogFilter
import com.hilex.app.audit.CommandOutputSearch
import com.hilex.core.model.ToolOperationClass
import com.hilex.feature.conversation.presentation.SessionRowUi
import com.hilex.ui.shared.indicatedVerticalScroll
import com.hilex.feature.conversation.R as ConversationR

@Composable
@Suppress("FunctionName", "LongMethod") // One declarative filter form with a single scoped request.
fun AuditScreen(
    service: CommandOutputSearch,
    sessions: List<SessionRowUi>,
    diagnostics: com.hilex.app.diagnostics.DiagnosticReportService,
    onReadiness: (() -> Unit)? = null,
    onCapabilities: (() -> Unit)? = null,
    onOpenCommand: (String, String) -> Unit = { _, _ -> },
) {
    var operations by rememberSaveable { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var outputSearch by rememberSaveable { mutableStateOf(false) }
    var logRevision by remember { mutableStateOf(0) }
    var storage by rememberSaveable { mutableStateOf(false) }
    var maintenance by rememberSaveable { mutableStateOf(false) }
    var live by rememberSaveable { mutableStateOf(false) }
    var browseSessions by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(16.dp).testTag("screen-audit")) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            androidx.compose.material3.FilterChip(
                selected = !operations,
                onClick = { operations = false },
                label = { Text(stringResource(R.string.log_all_events)) },
            )
            androidx.compose.material3.FilterChip(
                selected = operations,
                onClick = { operations = true },
                modifier = Modifier.testTag("log-operations"),
                label = { Text(stringResource(R.string.settings_operation_records)) },
            )
            TextButton({ browseSessions = true }, Modifier.testTag("log-browse-sessions")) {
                Text(stringResource(R.string.session_log_browse))
            }
            androidx.compose.foundation.layout.Box {
                TextButton({ more = true }, Modifier.testTag("log-more")) { Text(stringResource(R.string.log_more)) }
                DropdownMenu(more, { more = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.app_log_search)) },
                        onClick = {
                            more = false
                            live = true
                        },
                        modifier = Modifier.testTag("app-log-search"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.command_output_search)) },
                        onClick = {
                            more = false
                            outputSearch = true
                        },
                        modifier = Modifier.testTag("command-output-search"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.diagnostic_storage_title)) },
                        onClick = {
                            more = false
                            storage = true
                        },
                        modifier = Modifier.testTag("diagnostic-storage-open"),
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.settings_troubleshooting)) },
                        onClick = {
                            more = false
                            maintenance = true
                        },
                        modifier = Modifier.testTag("log-maintenance"),
                    )
                }
            }
        }
        if (operations) {
            OperationRecords(
                diagnostics,
                sessions,
                logRevision,
            )
        } else {
            LogBrowserSection(diagnostics, refresh = logRevision)
        }
    }
    if (outputSearch) CommandOutputSearchDialog(service, onOpenCommand) { outputSearch = false }
    if (live) AppLogSearchDialog(diagnostics) { live = false }
    if (browseSessions) SessionLogBrowser(diagnostics, null) { browseSessions = false }
    if (storage) {
        DiagnosticStorageDialog(diagnostics) {
            storage = false
            logRevision++
        }
    }
    if (maintenance) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { maintenance = false },
            title = { Text(stringResource(R.string.settings_troubleshooting)) },
            text = {
                Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                    TroubleshootingSection(diagnostics, onReadiness, onCapabilities)
                }
            },
            confirmButton = {
                TextButton({ maintenance = false }) { Text(stringResource(ConversationR.string.files_close)) }
            },
        )
    }
}

@Composable
@Suppress("FunctionName", "LongMethod")
private fun OperationRecords(
    diagnostics: com.hilex.app.diagnostics.DiagnosticReportService,
    sessions: List<SessionRowUi>,
    refresh: Int,
) {
    var sessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var tool by rememberSaveable { mutableStateOf("") }
    var operation by rememberSaveable { mutableStateOf<ToolOperationClass?>(null) }
    var fromDay by rememberSaveable { mutableStateOf("") }
    var toDay by rememberSaveable { mutableStateOf("") }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var keyword by rememberSaveable { mutableStateOf("") }
    val filter =
        AuditLogFilter.fromUi(
            sessionId,
            tool.trim().takeIf(String::isNotEmpty),
            operation,
            fromDay,
            toDay,
            keyword,
        )
    LogBrowserSection(diagnostics, operationFilter = filter, refresh = refresh) {
        OutlinedTextField(
            keyword,
            { keyword = it.take(256) },
            singleLine = true,
            label = { Text(stringResource(R.string.log_browser_query)) },
            modifier = Modifier.fillMaxWidth().testTag("audit-history-keyword"),
        )
        TextButton({ showFilters = true }, Modifier.testTag("log-operation-filters")) {
            Text(stringResource(if (filter.isEmpty) R.string.log_filters else R.string.log_filters_active))
        }
    }
    if (showFilters) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showFilters = false },
            title = { Text(stringResource(R.string.log_filters)) },
            text = {
                Column(Modifier.indicatedVerticalScroll(rememberScrollState())) {
                    FilterSelect(
                        "audit-filter-session",
                        stringResource(R.string.audit_filter_session),
                        stringResource(R.string.audit_all_sessions),
                        sessions.map { it.id to it.title },
                        sessionId,
                    ) { sessionId = it }
                    OutlinedTextField(
                        tool,
                        { tool = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.audit_filter_tool)) },
                        modifier = Modifier.fillMaxWidth().testTag("audit-filter-tool"),
                    )
                    FilterSelect(
                        "audit-filter-operationClass",
                        stringResource(ConversationR.string.approval_operation),
                        stringResource(R.string.audit_all_operations),
                        ToolOperationClass.entries.map {
                            it.name to stringResource(ApprovalUiMapper.operationLabel(it))
                        },
                        operation?.name,
                    ) { value -> operation = value?.let(ToolOperationClass::valueOf) }
                    AuditDateFilters(fromDay, { fromDay = it }, toDay, { toDay = it })
                }
            },
            dismissButton = {
                TextButton({
                    sessionId = null
                    tool = ""
                    keyword = ""
                    operation = null
                    fromDay = ""
                    toDay = ""
                }, Modifier.testTag("audit-clear-filters")) { Text(stringResource(R.string.audit_clear_filters)) }
            },
            confirmButton = {
                TextButton({ showFilters = false }, Modifier.testTag("log-filter-done")) {
                    Text(stringResource(ConversationR.string.files_close))
                }
            },
        )
    }
}

/** The 起始日期 / 结束日期 inputs (inclusive ISO days, system zone). */
@Composable
@Suppress("FunctionName")
private fun AuditDateFilters(
    fromDay: String,
    onFromDay: (String) -> Unit,
    toDay: String,
    onToDay: (String) -> Unit,
) {
    SettingsActions {
        OutlinedTextField(
            value = fromDay,
            onValueChange = onFromDay,
            modifier = Modifier.widthIn(min = 160.dp, max = 220.dp).testTag("audit-filter-from"),
            label = { Text(stringResource(R.string.audit_from_date)) },
            singleLine = true,
        )
        OutlinedTextField(
            value = toDay,
            onValueChange = onToDay,
            modifier = Modifier.widthIn(min = 160.dp, max = 220.dp).testTag("audit-filter-to"),
            label = { Text(stringResource(R.string.audit_to_date)) },
            singleLine = true,
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun FilterSelect(
    tag: String,
    label: String,
    placeholder: String,
    options: List<Pair<String, String>>,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = Modifier.widthIn(min = 140.dp, max = 220.dp).testTag(tag)) {
        Text(label, style = MaterialTheme.typography.labelSmall)
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text(
                selected?.let { value -> options.firstOrNull { it.first == value }?.second }
                    ?: placeholder,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(placeholder) },
                onClick = {
                    onSelect(null)
                    expanded = false
                },
            )
            options.forEach { (value, display) ->
                DropdownMenuItem(
                    text = { Text(display) },
                    onClick = {
                        onSelect(value)
                        expanded = false
                    },
                )
            }
        }
    }
}
