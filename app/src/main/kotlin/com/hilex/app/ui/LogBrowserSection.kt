@file:Suppress("FunctionName")

package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.approval.AuditLogFilter
import com.hilex.app.diagnostics.BackgroundDisplayDiagnostics
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticReportService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.hilex.feature.conversation.R as ConversationR

internal val sourceLabels =
    mapOf(
        "display" to R.string.log_source_display,
        "process" to R.string.log_source_process,
        "diagnostic" to R.string.log_source_diagnostic,
        "model" to R.string.log_source_model,
        "operation" to R.string.log_source_operation,
        "tool" to R.string.audit_filter_tool,
    )

internal val eventLabels =
    BackgroundDisplayDiagnostics.labels +
        mapOf(
            "process.start" to R.string.log_event_process_start,
            "process.crash" to R.string.log_event_process_crash,
            "diagnostic.preview" to R.string.log_event_diagnostic_preview,
            "operation.failure" to R.string.log_event_operation_failure,
            "model.failure" to R.string.log_event_model_failure,
            "model.attempt_started" to R.string.event_model_attempt_started,
            "model.attempt_finished" to R.string.event_model_attempt_finished,
            "model.retry_scheduled" to R.string.event_model_retry_scheduled,
            "model.exchange_started" to R.string.event_model_exchange_started,
            "model.exchange_finished" to R.string.event_model_exchange_finished,
            "model.exchange_retry_scheduled" to R.string.event_model_exchange_retry_scheduled,
            "tool.queued" to R.string.event_tool_queued,
            "tool.dispatch_started" to R.string.event_tool_dispatch_started,
            "tool.policy_decided" to R.string.event_tool_policy_decided,
            "tool.authorization_waiting" to R.string.event_tool_authorization_waiting,
            "tool.authorization_decided" to R.string.event_tool_authorization_decided,
            "tool.execution_started" to R.string.event_tool_execution_started,
            "tool.dispatch_finished" to R.string.event_tool_dispatch_finished,
            "tool.execution_finished" to R.string.event_tool_execution_finished,
        )

private val searchableEventLabels =
    eventLabels.mapKeys { (name, _) ->
        if (name in BackgroundDisplayDiagnostics.labels) com.hilex.app.diagnostics.DISPLAY_EVENT_PREFIX + name else name
    }

@Composable
internal fun LogBrowserSection(
    service: DiagnosticReportService,
    operationFilter: AuditLogFilter? = null,
    refresh: Int = 0,
    header: @Composable () -> Unit = {},
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedTurn by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSession by rememberSaveable { mutableStateOf<String?>(null) }
    val text = (operationFilter?.keyword ?: query).trim()
    val sources = sourceLabels.mapValues { stringResource(it.value) }
    val events = searchableEventLabels.mapValues { stringResource(it.value) }
    val filter =
        remember(text, operationFilter, sources, events) {
            browserFilter(operationFilter, text, sources, events)
        }
    val match = if (operationFilter == null) matchingTurn(service, text) else TurnMatch.NONE
    val controls: LazyListScope.() -> Unit = {
        item("filters") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                header()
                if (operationFilter == null) {
                    OutlinedTextField(
                        query,
                        { query = it.take(256) },
                        singleLine = true,
                        label = { Text(stringResource(R.string.log_browser_query)) },
                        modifier = Modifier.fillMaxWidth().testTag("log-search-query"),
                    )
                }
            }
        }
        if (match == TurnMatch.FOUND) {
            item {
                TextButton({ selectedTurn = text }, Modifier.testTag("log-open-matching-turn")) {
                    Text(stringResource(R.string.turn_log_open_calls))
                }
            }
        }
        if (match == TurnMatch.UNAVAILABLE) item { Text(stringResource(R.string.turn_log_error)) }
    }
    EventBrowserList(
        service,
        filter,
        Modifier.fillMaxWidth().testTag("log-search-list"),
        links =
            EventLinks(
                openOwner = if (operationFilter == null) { owner -> query = owner } else null,
                openSession = { selectedSession = it },
                openTurn = { selectedTurn = it },
            ),
        refresh = refresh,
        before = controls,
    )
    selectedTurn?.let { TurnLogBrowser(service, it) { selectedTurn = null } }
    selectedSession?.let { SessionLogBrowser(service, it) { selectedSession = null } }
}

@Composable
private fun matchingTurn(
    service: DiagnosticReportService,
    query: String,
): TurnMatch {
    var match by remember(service, query) { mutableStateOf(TurnMatch.NONE) }
    LaunchedEffect(service, query) {
        if (query.isNotEmpty()) {
            delay(250)
            match =
                try {
                    if (service.hasTurn(query)) TurnMatch.FOUND else TurnMatch.NONE
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    TurnMatch.UNAVAILABLE
                }
        }
    }
    return match
}

internal data class EventLinks(
    val openOwner: ((String) -> Unit)? = null,
    val openSession: ((String) -> Unit)? = null,
    val openTurn: ((String) -> Unit)? = null,
)

private enum class TurnMatch { NONE, FOUND, UNAVAILABLE }

@Composable
internal fun LogBrowserFrame(
    dismiss: () -> Unit,
    secondaryAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.log_browser_title)) },
        text = content,
        dismissButton = secondaryAction,
        confirmButton = { TextButton(dismiss) { Text(stringResource(ConversationR.string.files_close)) } },
    )
}
