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
import com.hilex.app.diagnostics.RetainedSessionActivity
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
                SessionPicker(service, { selected = it }, dismiss)
            }
        }
    }
}

private const val SESSION_PAGE_SIZE = 100

@Composable
private fun SessionPicker(
    service: DiagnosticReportService,
    select: (String) -> Unit,
    dismiss: () -> Unit,
) {
    var search by rememberSaveable { mutableStateOf<String?>(null) }
    val query = search.orEmpty().trim()
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, locale) }
    val sessionList = androidx.compose.runtime.key(query) { rememberLazyListState() }
    var limit by rememberSaveable(query) { mutableIntStateOf(SESSION_PAGE_SIZE) }
    var revision by remember { mutableIntStateOf(0) }
    val retained = retainedSessionActivity(service, revision)
    SessionLogFrame(
        refresh = { revision++ },
        dismiss = dismiss,
        identity = Triple(query, limit, revision),
        retained = retained,
        header = { SessionPickerSearch(search) { search = it } },
        load = {
            if (query.isNotBlank()) delay(200)
            retained to service.logSessions(query, limit + 1, retained)
        },
    ) { (loadedArchive, sessions) ->
        val showLoading = showLocalLoading(loadedArchive == null, service, revision)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp), state = sessionList) {
            if (showLoading) item { Text(stringResource(R.string.command_output_loading)) }
            if (loadedArchive?.incomplete == true) item { Text(stringResource(R.string.log_event_gap)) }
            if (loadedArchive != null && DiagnosticContext.ID.matches(query) && sessions.none { it.id == query }) {
                item {
                    TextButton({ select(query) }, Modifier.testTag("session-log-open-id")) {
                        Text(stringResource(R.string.session_log_current) + " · " + query)
                    }
                }
            }
            if (sessions.isEmpty() && loadedArchive?.incomplete == false) {
                item {
                    val label = if (query.isEmpty()) R.string.session_log_empty else R.string.session_log_no_sessions
                    Text(stringResource(label))
                }
            }
            items(sessions.take(limit), key = { it.id }) { session ->
                LogPickerRow("session-log-pick-${session.id}", { select(session.id) }) {
                    val title = session.title?.ifBlank { stringResource(R.string.reference_untitled) }
                    Text(title ?: stringResource(R.string.session_log_missing))
                    Text(date.format(Date(session.lastActivityAt)), style = MaterialTheme.typography.bodySmall)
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
private fun retainedSessionActivity(
    service: DiagnosticReportService,
    revision: Int,
): RetainedSessionActivity? {
    var retained by remember(service, revision) { mutableStateOf<RetainedSessionActivity?>(null) }
    LaunchedEffect(service, revision) {
        retained =
            try {
                service.retainedSessionActivity()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                RetainedSessionActivity(emptyMap(), incomplete = true)
            }
    }
    return retained
}

@Composable
private fun SessionPickerSearch(
    search: String?,
    change: (String) -> Unit,
) {
    if (search == null) {
        TextButton({ change("") }, Modifier.testTag("session-log-search")) {
            Text(stringResource(R.string.drawer_search_conversations))
        }
    } else {
        OutlinedTextField(
            search,
            change,
            singleLine = true,
            label = { Text(stringResource(R.string.session_log_search)) },
            modifier = Modifier.fillMaxWidth().testTag("session-log-query"),
        )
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
                sessionHistory(log, status, date, openTurn, sessionId, revision)
            }
        }
    }
}

private fun LazyListScope.sessionHistory(
    log: SessionLog?,
    status: Int,
    date: DateFormat,
    openTurn: (String) -> Unit,
    sessionId: String,
    revision: Int,
) {
    item { Text(stringResource(R.string.log_history_evidence), style = MaterialTheme.typography.titleMedium) }
    val turns = log?.turns
    if (turns.isNullOrEmpty()) {
        val label = if (turns == null) status else R.string.session_log_no_turns
        item { LogReadStatus(label, sessionId, revision) }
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
    refresh: () -> Unit,
    identity: Any,
    retained: RetainedSessionActivity?,
    header: @Composable () -> Unit = {},
    load: suspend () -> T?,
    content: @Composable (T) -> Unit,
) {
    var value by remember(identity) { mutableStateOf<T?>(null) }
    var status by remember(identity) { mutableIntStateOf(R.string.command_output_loading) }
    LaunchedEffect(identity, retained) {
        try {
            value = load()
            status = R.string.session_log_missing
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            value = null
            status = R.string.turn_log_error
        }
    }
    LogBrowserFrame(dismiss, secondaryAction = {
        TextButton(refresh) { Text(stringResource(R.string.files_refresh)) }
    }) {
        Column {
            header()
            value?.let { content(it) } ?: LogReadStatus(status, identity)
        }
    }
}
