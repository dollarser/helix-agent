package com.hilex.app.scheduled

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledOccurrence
import com.hilex.core.storage.scheduled.ScheduledOccurrenceHistory
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import java.time.Instant
import java.time.ZoneId
import com.hilex.ui.shared.R as SharedR

internal class ScheduledRuleBrowser {
    var historyId by mutableStateOf<String?>(null)
    var immediate by mutableStateOf<ScheduledAgentRule?>(null)
    var replay by mutableStateOf<ScheduledOccurrence?>(null)
}

internal class ScheduledRuleActions(
    val service: ScheduledAgentService,
    val edit: (ScheduledAgentRule?) -> Unit,
    val launch: (suspend () -> Unit) -> Unit,
    val openRecord: (ScheduledRunRecord) -> Unit,
) {
    fun open(occurrence: ScheduledOccurrence) = launch { openRecord(service.historyRecord(occurrence)) }
}

@Composable
@Suppress("FunctionName")
internal fun ScheduledRuleList(
    rules: List<ScheduledAgentRule>,
    browser: ScheduledRuleBrowser,
    actions: ScheduledRuleActions,
    error: Boolean,
    back: () -> Unit,
) {
    val occurrences by actions.service.occurrences.collectAsStateWithLifecycle(emptyList())
    LazyColumn(Modifier.padding(16.dp).testTag("scheduled-list"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            TextButton(onClick = back) { Text(stringResource(SharedR.string.common_back)) }
            Text(stringResource(R.string.scheduled_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.scheduled_result_hint), style = MaterialTheme.typography.bodySmall)
            if (error) Text(stringResource(R.string.scheduled_error))
            Button(onClick = { actions.edit(null) }, Modifier.testTag("scheduled-new")) {
                Text(stringResource(R.string.scheduled_new))
            }
        }
        items(rules, key = { "rule:${it.id}" }) { rule ->
            ScheduledRuleRow(rule, occurrences.firstOrNull { it.occurrence.ruleId == rule.id }, browser, actions)
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ScheduledRuleRow(
    rule: ScheduledAgentRule,
    latest: ScheduledOccurrenceHistory?,
    browser: ScheduledRuleBrowser,
    actions: ScheduledRuleActions,
) {
    Text(rule.title, style = MaterialTheme.typography.titleMedium)
    ScheduledCalendarSummary(rule)
    val needsConfirmation = rule.scopeHash.isBlank() || rule.status == "SCOPE_CHANGED"
    val editLabel = if (needsConfirmation) R.string.scheduled_edit else R.string.scheduled_edit_task
    Text(
        if (needsConfirmation) {
            stringResource(
                R.string.app_backup_task_reconfirm,
            )
        } else {
            scheduledStatus(rule.status)
        },
    )
    TextButton(onClick = { actions.edit(rule) }) { Text(stringResource(editLabel)) }
    if (latest != null) {
        val state = latest.lastAttemptState ?: latest.occurrence.outcome
        Text(stringResource(R.string.scheduled_latest, scheduledStatus(state)))
        if (state in setOf("WAITING", "COMPLETED", "UNKNOWN")) {
            TextButton(onClick = {
                actions.open(latest.occurrence)
            }) { Text(stringResource(runActionLabel(state))) }
        }
    }
    TextButton(onClick = { browser.historyId = rule.id }, modifier = Modifier.testTag("scheduled-history-${rule.id}")) {
        Text(stringResource(R.string.scheduled_history))
    }
    if (!needsConfirmation && rule.creator == "LOCAL_USER") {
        TextButton(
            onClick = { browser.immediate = rule },
            modifier = Modifier.testTag("scheduled-run-now-${rule.id}"),
        ) {
            Text(stringResource(R.string.scheduled_run_now))
        }
    }
    if (rule.enabled) {
        TextButton(onClick = {
            actions.launch { actions.service.pause(rule.id, rule.revision) }
        }, Modifier.testTag("scheduled-pause-${rule.id}")) { Text(stringResource(R.string.scheduled_pause)) }
    }
}

@Composable
@Suppress("FunctionName")
internal fun ScheduledRuleHistory(
    id: String,
    rule: ScheduledAgentRule?,
    browser: ScheduledRuleBrowser,
    actions: ScheduledRuleActions,
    error: Boolean,
    back: () -> Unit,
) {
    val records by remember(id, actions.service) {
        actions.service.occurrencesForRule(id)
    }.collectAsStateWithLifecycle(initialValue = null)
    LazyColumn(Modifier.padding(16.dp).testTag("scheduled-list"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            TextButton(onClick = back) { Text(stringResource(SharedR.string.common_back)) }
            Text(stringResource(R.string.scheduled_history), style = MaterialTheme.typography.titleLarge)
            Text(rule?.title.orEmpty())
        }
        if (records?.isEmpty() == true) item { Text(stringResource(R.string.scheduled_history_empty)) }
        if (error) item { Text(stringResource(R.string.scheduled_error)) }
        items(records.orEmpty(), key = { row ->
            val occurrence = row.occurrence
            "occ:${occurrence.ruleId}:${occurrence.revision}:${occurrence.dueAt}"
        }) { row ->
            ScheduledOccurrenceRow(row, rule, browser, actions)
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ScheduledOccurrenceRow(
    row: ScheduledOccurrenceHistory,
    rule: ScheduledAgentRule?,
    browser: ScheduledRuleBrowser,
    actions: ScheduledRuleActions,
) {
    val occurrence = row.occurrence
    val original = remember(occurrence.ruleJson) { ScheduledRuleSnapshot.decode(occurrence.ruleJson) }
    val instant = Instant.ofEpochMilli(occurrence.dueAt).atZone(ZoneId.of(original.zone))
    Text(original.title + " · " + instant)
    val state = row.lastAttemptState ?: occurrence.outcome
    Text(scheduledStatus(state))
    TextButton(
        onClick = {
            actions.open(occurrence)
        },
        modifier =
            Modifier.testTag(
                "scheduled-result-${occurrence.ruleId}:${occurrence.revision}:${occurrence.dueAt}",
            ),
    ) { Text(stringResource(runActionLabel(state))) }
    if (row.lastAttemptState in ScheduledAgentService.ACTIVE || row.lastAttemptState == "UNKNOWN") {
        TextButton(onClick = {
            actions.launch { actions.service.stop(occurrence.lastAttemptId) }
        }) { Text(stringResource(R.string.scheduled_stop)) }
    }
    if (rule != null && rule.revision == original.revision && rule.status == "SCOPE_CHANGED") {
        TextButton(onClick = { actions.edit(rule) }) { Text(stringResource(R.string.scheduled_edit)) }
    } else if (occurrence.outcome in ScheduledAgentService.REPLAYABLE && original.scopeHash.isNotBlank()) {
        TextButton(
            onClick = { browser.replay = occurrence },
            modifier =
                Modifier.testTag(
                    "scheduled-retry-${occurrence.ruleId}:${occurrence.revision}:${occurrence.dueAt}",
                ),
        ) { Text(stringResource(R.string.scheduled_retry)) }
    }
}

@Composable
@Suppress("FunctionName")
internal fun ScheduledRunConfirmations(
    browser: ScheduledRuleBrowser,
    service: ScheduledAgentService,
) {
    browser.immediate?.let { rule -> ScheduledRunNowConfirmation(rule, browser, service) }
    browser.replay?.let { occurrence -> ScheduledRetryConfirmation(occurrence, browser, service) }
}

@Composable
@Suppress("FunctionName")
private fun ScheduledRunNowConfirmation(
    rule: ScheduledAgentRule,
    browser: ScheduledRuleBrowser,
    service: ScheduledAgentService,
) {
    AlertDialog(
        onDismissRequest = { browser.immediate = null },
        title = { Text(stringResource(R.string.scheduled_run_now)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.scheduled_run_now_hint))
                Text(rule.title)
                Text(rule.prompt)
                ScheduledScopePreview(ScheduledAgentScope.decode(rule.scopeJson))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    browser.immediate = null
                    service.runNow(rule.id, rule.revision)
                },
                modifier =
                    Modifier.testTag(
                        "scheduled-run-now-confirm",
                    ),
            ) { Text(stringResource(R.string.scheduled_run_now)) }
        },
        dismissButton = {
            TextButton(
                onClick = { browser.immediate = null },
            ) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun ScheduledRetryConfirmation(
    occurrence: ScheduledOccurrence,
    browser: ScheduledRuleBrowser,
    service: ScheduledAgentService,
) {
    val original = ScheduledRuleSnapshot.decode(occurrence.ruleJson)
    val bound = ScheduledAgentScope.decode(original.scopeJson)
    AlertDialog(
        onDismissRequest = { browser.replay = null },
        title = { Text(stringResource(R.string.scheduled_retry)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("scheduled-retry-preview")) {
                Text(stringResource(R.string.scheduled_retry_scope))
                Text(original.prompt)
                ScheduledScopePreview(bound)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                browser.replay = null
                service.retryAsync(
                    occurrence.ruleId,
                    occurrence.revision,
                    occurrence.dueAt,
                    occurrence.lastAttemptId,
                )
            }) { Text(stringResource(R.string.scheduled_confirm_retry)) }
        },
        dismissButton = {
            TextButton(onClick = { browser.replay = null }, modifier = Modifier.testTag("scheduled-retry-cancel")) {
                Text(stringResource(SharedR.string.common_cancel))
            }
        },
    )
}

private fun runActionLabel(state: String): Int =
    when (state) {
        "COMPLETED" -> R.string.scheduled_result
        "WAITING" -> R.string.scheduled_open_approval
        else -> R.string.scheduled_details
    }
