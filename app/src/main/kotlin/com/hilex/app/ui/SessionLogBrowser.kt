@file:Suppress("FunctionName")

package com.hilex.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticContext
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticReportService
import com.hilex.app.diagnostics.SessionLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@Composable
internal fun SessionLogBrowser(
    service: DiagnosticReportService,
    initialSession: String?,
    dismiss: () -> Unit,
) {
    var selected by rememberSaveable(initialSession) { mutableStateOf(initialSession) }
    var turn by rememberSaveable(selected) { mutableStateOf<String?>(null) }
    val query = rememberSaveable { mutableStateOf("") }
    val pickerState = rememberSaveableStateHolder()
    val turnList = androidx.compose.runtime.key(selected) { rememberLazyListState() }
    val sessionId = selected
    val turnId = turn
    when {
        turnId != null -> {
            TurnLogBrowser(service, turnId) { turn = null }
        }

        sessionId != null -> {
            SessionEvents(service, sessionId, turnList, { turn = it }) {
                if (initialSession == null) selected = null else dismiss()
            }
        }

        else -> {
            pickerState.SaveableStateProvider("picker") {
                SessionPicker(service, query.value, { query.value = it }, { selected = it }, dismiss)
            }
        }
    }
}

private const val SESSION_PAGE_SIZE = 100

@Composable
private fun SessionPicker(
    service: DiagnosticReportService,
    query: String,
    changeQuery: (String) -> Unit,
    select: (String) -> Unit,
    dismiss: () -> Unit,
) {
    val sessionList = androidx.compose.runtime.key(query) { rememberLazyListState() }
    var limit by rememberSaveable(query) { mutableIntStateOf(SESSION_PAGE_SIZE) }
    SessionLogFrame(
        dismiss = dismiss,
        identity = query to limit,
        header = {
            OutlinedTextField(
                query,
                changeQuery,
                singleLine = true,
                label = { Text(stringResource(R.string.session_log_search)) },
                modifier = Modifier.fillMaxWidth().testTag("session-log-query"),
            )
        },
        load = {
            if (query.isNotBlank()) delay(200)
            service.logSessions(query.trim(), limit + 1)
        },
    ) { sessions ->
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp), state = sessionList) {
            val exactId = query.trim()
            if (DiagnosticContext.ID.matches(exactId) && sessions.none { it.id == exactId }) {
                item {
                    TextButton({ select(exactId) }, Modifier.testTag("session-log-open-id")) {
                        Text(stringResource(R.string.session_log_current) + " · " + exactId)
                    }
                }
            }
            if (sessions.isEmpty()) item { Text(stringResource(R.string.session_log_no_sessions)) }
            items(sessions.take(limit), key = { it.id }) { session ->
                LogPickerRow("session-log-pick-${session.id}", { select(session.id) }) {
                    Text(session.title.ifBlank { stringResource(R.string.reference_untitled) })
                    Text(session.id, style = MaterialTheme.typography.bodySmall)
                }
            }
            if (sessions.size > limit) {
                item {
                    TextButton({ limit += SESSION_PAGE_SIZE }) { Text(stringResource(R.string.session_log_more)) }
                }
            }
        }
    }
}

@Composable
private fun SessionEvents(
    service: DiagnosticReportService,
    sessionId: String,
    turnList: LazyListState,
    openTurn: (String) -> Unit,
    dismiss: () -> Unit,
) {
    var revision by remember { mutableIntStateOf(0) }
    var log by remember(service, sessionId, revision) { mutableStateOf<SessionLog?>(null) }
    var status by remember(service, sessionId, revision) { mutableIntStateOf(R.string.command_output_loading) }
    LaunchedEffect(service, sessionId, revision) {
        try {
            log = service.sessionLog(sessionId)
            status = R.string.session_log_missing
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            status = R.string.diagnostic_storage_error
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
    LogBrowserFrame(dismiss, secondaryAction = {
        TextButton({ revision++ }) { Text(stringResource(R.string.files_refresh)) }
    }) {
        Column {
            log?.session?.let {
                Text(
                    it.title.ifBlank { stringResource(R.string.reference_untitled) },
                    Modifier.testTag("session-title-${it.id}"),
                )
            }
            Text(sessionId, style = MaterialTheme.typography.bodySmall)
            EventBrowserList(
                service,
                DiagnosticFilter(sessionId = sessionId),
                Modifier.fillMaxWidth().heightIn(max = 380.dp),
                listState = turnList,
                refresh = revision,
                links = EventLinks(openTurn = openTurn),
            ) {
                sessionHistory(log, status, date, openTurn)
            }
        }
    }
}

private fun LazyListScope.sessionHistory(
    log: SessionLog?,
    status: Int,
    date: DateFormat,
    openTurn: (String) -> Unit,
) {
    item { Text(stringResource(R.string.log_history_evidence), style = MaterialTheme.typography.titleMedium) }
    val turns = log?.turns
    if (turns.isNullOrEmpty()) {
        val label = if (turns == null) status else R.string.session_log_no_turns
        item { Text(stringResource(label)) }
    }
    itemsIndexed(turns.orEmpty(), key = { _, row -> "turn-${row.id}" }) { index, row ->
        LogPickerRow("session-log-turn-${row.id}", { openTurn(row.id) }) {
            Text(stringResource(R.string.session_log_turn, index + 1) + " · " + date.format(Date(row.startedAt)))
            row.summary?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun LogPickerRow(
    tag: String,
    click: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(onClick = click)
            .padding(vertical = 6.dp),
    ) {
        HorizontalDivider()
        content()
    }
}

@Composable
private fun <T : Any> SessionLogFrame(
    dismiss: () -> Unit,
    identity: Any,
    header: @Composable () -> Unit = {},
    load: suspend () -> T?,
    content: @Composable (T) -> Unit,
) {
    var revision by remember { mutableIntStateOf(0) }
    var value by remember(identity, revision) { mutableStateOf<T?>(null) }
    var status by remember(identity, revision) { mutableIntStateOf(R.string.command_output_loading) }
    LaunchedEffect(identity, revision) {
        try {
            value = load()
            status = R.string.session_log_missing
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            status = R.string.turn_log_error
        }
    }
    LogBrowserFrame(dismiss, secondaryAction = {
        TextButton({ revision++ }) { Text(stringResource(R.string.files_refresh)) }
    }) {
        Column {
            header()
            value?.let { content(it) } ?: Text(stringResource(status))
        }
    }
}
