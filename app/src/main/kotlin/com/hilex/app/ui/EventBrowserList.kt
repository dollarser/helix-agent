@file:Suppress("FunctionName")

package com.hilex.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticCursor
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticGapReason
import com.hilex.app.diagnostics.DiagnosticLogEntry
import com.hilex.app.diagnostics.DiagnosticPage
import com.hilex.app.diagnostics.DiagnosticReportService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

/** A single scroll surface for optional historical evidence and one bounded page of producer events. */
@Composable
internal fun EventBrowserList(
    service: DiagnosticReportService,
    filter: DiagnosticFilter?,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    refresh: Int = 0,
    links: EventLinks = EventLinks(),
    before: LazyListScope.() -> Unit = {},
) {
    var cursor by remember(service, filter, refresh) { mutableStateOf<DiagnosticCursor?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var page by remember(service, filter, cursor, refresh, retry) { mutableStateOf<DiagnosticPage?>(null) }
    var failed by remember(service, filter, cursor, refresh, retry) { mutableStateOf(false) }
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(service, filter, cursor, refresh, retry) {
        if (filter == null) return@LaunchedEffect
        try {
            if (filter.keyword.isNotEmpty() && cursor == null) delay(200)
            page = service.queryEvents(filter, cursor)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            failed = true
        }
    }
    Column {
        LazyColumn(modifier.weight(1f, fill = false), state = listState) {
            before()
            item("producer-heading") {
                Text(stringResource(R.string.log_producer_events), style = MaterialTheme.typography.titleMedium)
            }
            if (filter == null) {
                item { Text(stringResource(R.string.log_invalid_date_range)) }
                return@LazyColumn
            }
            val current = page
            when {
                failed -> {
                    item {
                        Text(stringResource(R.string.audit_search_failed))
                        TextButton({ retry++ }) { Text(stringResource(R.string.files_refresh)) }
                    }
                }

                current == null -> {
                    item { LogReadStatus(R.string.command_output_loading, service, filter, cursor, refresh, retry) }
                }

                else -> {
                    eventPage(current, links, { detail = it }, { next ->
                        listState.rewindEventPage(current.entries.size)
                        cursor = next
                    }, {
                        cursor = null
                        retry++
                    })
                }
            }
        }
        if (filter != null) RuntimeLogExportAction(filter)
    }
    detail?.let { DiagnosticDetailDialog(service, it) { detail = null } }
}

private fun LazyListScope.eventPage(
    page: DiagnosticPage,
    links: EventLinks,
    detail: (String) -> Unit,
    advance: (DiagnosticCursor) -> Unit,
    restart: () -> Unit,
) {
    if (page.gaps.isNotEmpty()) {
        item {
            Column {
                Text(stringResource(R.string.log_event_gap))
                for (reason in page.gaps.map { it.reason }.distinct()) {
                    val label =
                        when (reason) {
                            DiagnosticGapReason.UNRECOGNIZED_FILE -> R.string.log_gap_unrecognized_file
                            DiagnosticGapReason.UNREADABLE_SEGMENT -> R.string.log_gap_unreadable_segment
                            DiagnosticGapReason.INVALID_RECORD -> R.string.log_gap_invalid_record
                        }
                    Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (page.entries.isEmpty()) item { Text(stringResource(R.string.log_browser_empty)) }
    itemsIndexed(page.entries, key = { _, event -> "event-${event.id}" }) { index, event ->
        EventRow(index, event, { detail(event.id) }, links)
    }
    page.next?.let { next -> item("next-page") { NextEventPage { advance(next) } } }
    item {
        TextButton(
            restart,
            Modifier.testTag("audit-history-restart"),
        ) { Text(stringResource(R.string.audit_search_restart)) }
    }
}

private fun LazyListState.rewindEventPage(count: Int) {
    val footer = layoutInfo.visibleItemsInfo.firstOrNull { it.key == "next-page" } ?: return
    requestScrollToItem((footer.index - count).coerceAtLeast(0))
}

@Composable
private fun NextEventPage(onClick: () -> Unit) {
    TextButton(onClick, Modifier.testTag("audit-history-next")) { Text(stringResource(R.string.audit_search_more)) }
}

@Composable
private fun EventRow(
    index: Int,
    event: DiagnosticLogEntry,
    openDetail: () -> Unit,
    links: EventLinks,
) {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, locale) }
    Column(Modifier.fillMaxWidth().testTag("log-entry-$index").clickable(onClick = openDetail)) {
        HorizontalDivider()
        val label = eventLabels[event.event]?.let { stringResource(it) }
        Text(label ?: event.event, style = MaterialTheme.typography.titleSmall)
        val source = sourceLabels[event.source]?.let { stringResource(it) } ?: event.source
        Text("$source · ${format.format(Date(event.observedAt))}", style = MaterialTheme.typography.bodySmall)
        if (label != null) Text(event.event, style = MaterialTheme.typography.labelSmall)
        EventMetadata(event, links)
        if (event.cleared) Text(stringResource(R.string.diagnostic_storage_cleared))
    }
}

@Composable
private fun EventMetadata(
    event: DiagnosticLogEntry,
    links: EventLinks,
) {
    event.owner?.let { owner ->
        if (links.openOwner == null) Text(owner) else TextButton({ links.openOwner(owner) }) { Text(owner) }
    }
    event.context.toolName?.let { Text(it) }
    EventMeasuredDuration(event)
    event.context.sessionId?.let { id ->
        if (links.openSession == null) Text(id) else TextButton({ links.openSession(id) }) { Text(id) }
    }
    event.context.turnId?.let { id ->
        val title = stringResource(R.string.turn_log_identity, id)
        if (links.openTurn == null) Text(title) else TextButton({ links.openTurn(id) }) { Text(title) }
    }
    event.context.modelCallId?.let { Text(stringResource(R.string.event_model_call_id, it)) }
    event.context.toolCallId?.let { Text(stringResource(R.string.event_tool_call_id, it)) }
}

@Composable
private fun EventMeasuredDuration(event: DiagnosticLogEntry) {
    event.measuredMs?.let { millis ->
        val label =
            when (event.event) {
                "tool.dispatch_started" -> R.string.turn_log_queue
                "tool.authorization_decided" -> R.string.turn_log_approval
                "tool.execution_finished" -> R.string.turn_log_execution
                else -> null
            }
        label?.let { Text(stringResource(it, stringResource(R.string.turn_log_millis, millis))) }
    }
}
