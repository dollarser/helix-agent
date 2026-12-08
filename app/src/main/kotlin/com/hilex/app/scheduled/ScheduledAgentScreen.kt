package com.hilex.app.scheduled

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import com.hilex.app.R
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import com.hilex.core.storage.scheduled.ScheduledRuleSnapshot
import com.hilex.feature.conversation.application.ConversationTurnLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
private fun ScheduledExternalReview(
    service: ScheduledAgentService,
    rules: List<ScheduledAgentRule>?,
    onOpen: (ScheduledAgentRule) -> Unit,
) {
    val requested by service.openRequest.collectAsStateWithLifecycle()
    requested?.takeUnless { it.result }?.let { pending ->
        val rule = rules?.firstOrNull { it.id == pending.ruleId }
        AlertDialog(
            onDismissRequest = { service.openRequest.compareAndSet(pending, null) },
            modifier = Modifier.testTag("scheduled-external-review"),
            title = { Text(stringResource(R.string.scheduled_external_title)) },
            text = {
                if (rules == null) {
                    CircularProgressIndicator()
                } else {
                    Text(rule?.title ?: stringResource(R.string.scheduled_external_missing))
                }
            },
            confirmButton = {
                TextButton(enabled = rule != null, onClick = {
                    rule?.let(onOpen)
                    service.openRequest.compareAndSet(pending, null)
                }, modifier = Modifier.testTag("scheduled-external-open")) {
                    Text(stringResource(R.string.scheduled_edit))
                }
            },
            dismissButton = {
                TextButton(onClick = { service.openRequest.compareAndSet(pending, null) }) {
                    Text(stringResource(SharedR.string.common_cancel))
                }
            },
        )
    }
}

@Composable
@Suppress("FunctionName", "LongMethod") // Local list/editor navigation, all effects go through the service.
fun ScheduledAgentScreen(
    service: ScheduledAgentService,
    onBack: () -> Unit,
    onOpenResult: (ConversationTurnLocation) -> Unit,
    initialSessionId: String? = null,
) {
    val rules = service.rules.collectAsStateWithLifecycle(initialValue = null).value
    val failure by service.failure.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var editing by remember(initialSessionId) { mutableStateOf(initialSessionId != null) }
    var creationSession by remember(initialSessionId) { mutableStateOf(initialSessionId) }
    val browser = remember { ScheduledRuleBrowser() }
    var selected by remember { mutableStateOf<ScheduledAgentRule?>(null) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(service) {
        scheduledUiAction({ error = true }) { service.observeRecovery() }
    }
    var details by remember { mutableStateOf<ScheduledRunRecord?>(null) }
    val openRecord: (ScheduledRunRecord) -> Unit = { record ->
        val location = record.location
        if (location != null) onOpenResult(location) else details = record
    }
    ScheduledResultRequest(service, onMissing = {
        editing = false
        error = true
    }) {
        editing = false
        openRecord(it)
    }
    details?.let { record -> ScheduledRunDetails(record) { details = null } }
    ScheduledExternalReview(service, rules) { rule ->
        selected = rule
        editing = true
    }
    if (editing) {
        ScheduledAgentEditor(service, selected, creationSession) {
            if (initialSessionId != null) onBack() else editing = false
        }
        return
    }
    val actions =
        ScheduledRuleActions(
            service,
            edit = { rule ->
                selected = rule
                if (rule == null) creationSession = null
                editing = true
            },
            launch = { action -> scope.launch { scheduledUiAction({ error = true }, action) } },
            openRecord = openRecord,
        )
    val id = browser.historyId
    if (id == null) {
        BackHandler(onBack = onBack)
        ScheduledRuleList(rules.orEmpty(), browser, actions, error || failure, onBack)
    } else {
        val back = { browser.historyId = null }
        BackHandler(onBack = back)
        androidx.compose.runtime.key(id) {
            ScheduledRuleHistory(id, rules?.firstOrNull { it.id == id }, browser, actions, error || failure, back)
        }
    }
    ScheduledRunConfirmations(browser, service)
}

@Composable
@Suppress("FunctionName")
internal fun ScheduledCalendarSummary(rule: ScheduledAgentRule) {
    val anchor = LocalDateTime.parse(rule.localTime)
    val time = anchor.toLocalTime().toString()
    val cadence =
        when (rule.repeat) {
            "ONCE" -> {
                stringResource(R.string.scheduled_once, "${anchor.toLocalDate()} $time")
            }

            "DAILY" -> {
                stringResource(R.string.scheduled_daily, time)
            }

            "WEEKLY" -> {
                val weekday = anchor.dayOfWeek.getDisplayName(TextStyle.FULL, LocalConfiguration.current.locales[0])
                stringResource(R.string.scheduled_weekly, weekday, time)
            }

            "MONTHLY" -> {
                stringResource(R.string.scheduled_monthly, anchor.dayOfMonth, time)
            }

            else -> {
                rule.repeat
            }
        }
    Text("$cadence · ${rule.zone}")
    val next = rule.nextAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of(rule.zone)) }
    if (next == null) {
        Text(stringResource(R.string.scheduled_no_next))
    } else {
        Text(stringResource(R.string.scheduled_next, "${next.toLocalDate()} ${next.toLocalTime()} ${next.offset}"))
    }
}

@Composable
@Suppress("FunctionName")
internal fun ScheduledScopePreview(bound: ScheduledAgentScope) {
    Text(bound.sessionTitle)
    Text(
        stringResource(R.string.scheduled_runtime_review, ScheduledRuntimeBudget.seconds(bound.maxRuntimeMillis)),
        Modifier.testTag("scheduled-runtime-preview"),
    )
    Text("${bound.providerName} · ${bound.model} · ${bound.origin}", Modifier.testTag("scheduled-scope-target"))
    Text(stringResource(R.string.scheduled_disclosure, bound.workspace, bound.toolCount))
}

@Composable
@Suppress("FunctionName")
private fun ScheduledResultRequest(
    service: ScheduledAgentService,
    onMissing: () -> Unit,
    onRecord: (ScheduledRunRecord) -> Unit,
) {
    val requested by service.openRequest.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(requested, lifecycle) {
        val pending = requested?.takeIf { it.result } ?: return@LaunchedEffect
        scheduledUiAction({
            if (service.openRequest.compareAndSet(pending, null)) onMissing()
        }) {
            val record = service.resultRecord(pending.ruleId, pending.requestId)
            lifecycle.withResumed {
                if (service.openRequest.compareAndSet(pending, null)) {
                    if (record == null) onMissing() else onRecord(record)
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ScheduledRunDetails(
    record: ScheduledRunRecord,
    close: () -> Unit,
) {
    val occurrence = record.occurrence
    val original = remember(occurrence.ruleJson) { ScheduledRuleSnapshot.decode(occurrence.ruleJson) }
    val zone = ZoneId.of(original.zone)
    AlertDialog(
        onDismissRequest = close,
        modifier = Modifier.testTag("scheduled-occurrence-details"),
        title = { Text(original.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(Instant.ofEpochMilli(occurrence.dueAt).atZone(zone).toString())
                occurrence.skippedThrough?.let { Text("– " + Instant.ofEpochMilli(it).atZone(zone)) }
                Text(scheduledStatus(record.state))
                Text(original.prompt)
            }
        },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(SharedR.string.common_back)) } },
    )
}

@Composable
internal fun scheduledStatus(value: String): String = stringResource(statusLabels[value] ?: R.string.scheduled_unknown)

private val statusLabels =
    mapOf(
        "PAUSED" to R.string.scheduled_disabled,
        "PENDING" to R.string.scheduled_pending,
        "ENQUEUED" to R.string.scheduled_pending,
        "FINISHED" to R.string.scheduled_finished,
        "COMPLETED" to R.string.scheduled_completed,
        "MISSED" to R.string.reminder_missed,
        "BUSY" to R.string.scheduled_busy,
        "ADMITTING" to R.string.scheduled_running,
        "RUNNING" to R.string.scheduled_running,
        "STOP_REQUESTED" to R.string.scheduled_stopping,
        "WAITING" to R.string.scheduled_waiting,
        "CANCELLED" to R.string.reminder_cancelled,
        "FAILED" to R.string.scheduled_failed,
        "SCOPE_CHANGED" to R.string.app_backup_task_reconfirm,
        "INTERRUPTED" to R.string.scheduled_interrupted,
    )

@Suppress("TooGenericExceptionCaught") // UI failure remains visible and never returns a success receipt.
internal suspend fun scheduledUiAction(onError: () -> Unit, action: suspend () -> Unit) {
    try {
        action()
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        onError()
    }
}
