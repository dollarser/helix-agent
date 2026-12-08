package com.hilex.app.scheduled

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.core.storage.scheduled.ScheduledAgentRule
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import com.hilex.ui.shared.R as SharedR

// A stable editor identity and an immutable confirmation preview.
@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod")
internal fun ScheduledAgentEditor(
    service: ScheduledAgentService,
    original: ScheduledAgentRule?,
    initialSessionId: String? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val id = remember(original?.id) { original?.id ?: UUID.randomUUID().toString() }
    var title by remember(id) { mutableStateOf(original?.title.orEmpty()) }
    var prompt by remember(id) { mutableStateOf(original?.prompt.orEmpty()) }
    var sessionId by remember(id) { mutableStateOf(original?.sessionId ?: initialSessionId.orEmpty()) }
    var local by remember(id) { mutableStateOf(original?.localTime ?: defaultScheduledTime()) }
    var zone by remember(id) { mutableStateOf(original?.zone ?: ZoneId.systemDefault().id) }
    var repeat by remember(id) { mutableStateOf(original?.repeat ?: "ONCE") }
    var runtime by remember(id) {
        mutableStateOf(
            ScheduledRuntimeBudget.seconds(original?.runtimeBudgetMillis ?: ScheduledRuntimeBudget.DEFAULT_MILLIS),
        )
    }
    var enabled by remember(id) { mutableStateOf(original?.enabled ?: false) }
    var advanced by remember(id) { mutableStateOf(false) }
    var checked by remember(id) { mutableStateOf(false) }
    var choosingSession by remember(id) { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<ScheduledSessionChoice>?>(null) }
    var prepared by remember { mutableStateOf<PreparedScheduledRule?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(service) { scheduledUiAction({ error = true }) { choices = service.sessions() } }
    val session = choices.orEmpty().firstOrNull { it.id == sessionId }
    val validZone = remember(zone) { runCatching { ZoneId.of(zone) }.getOrNull() }
    val budget = remember(runtime) { runCatching { ScheduledRuntimeBudget.parseSeconds(runtime) }.getOrNull() }
    val date = LocalDateTime.parse(local)
    val keepCalendar =
        original?.enabled == true && original.localTime == local && original.zone == zone && original.repeat == repeat
    val pastOnce =
        enabled && repeat == "ONCE" && !keepCalendar && validZone != null &&
            !date.atZone(validZone).toInstant().isAfter(Instant.now())
    val editorState = rememberLazyListState()
    BackHandler(enabled = !busy, onBack = onBack)
    LazyColumn(
        Modifier.padding(16.dp).testTag("scheduled-editor"),
        state = editorState,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.reminder_back_discard)) }
            val heading = if (original == null) R.string.scheduled_new else R.string.scheduled_edit
            Text(stringResource(heading), style = MaterialTheme.typography.titleLarge)
            if (error) Text(stringResource(R.string.scheduled_error), Modifier.testTag("scheduled-editor-error"))
            OutlinedTextField(
                title,
                { title = it.take(160) },
                Modifier.fillMaxWidth().testTag("scheduled-name"),
                label = { Text(stringResource(R.string.reminder_name)) },
                isError = checked && title.isBlank(),
            )
            if (checked && title.isBlank()) FieldError(R.string.scheduled_name_error)
            OutlinedTextField(
                prompt,
                { prompt = it.take(6000) },
                Modifier.fillMaxWidth().testTag("scheduled-prompt"),
                label = { Text(stringResource(R.string.scheduled_prompt)) },
                isError = checked && prompt.isBlank(),
            )
            if (checked && prompt.isBlank()) FieldError(R.string.scheduled_prompt_error)
            TextButton(
                onClick = { choosingSession = !choosingSession },
                modifier = Modifier.testTag("scheduled-session-picker"),
            ) {
                Text(session?.title ?: sessionId.ifBlank { stringResource(R.string.scheduled_session) })
            }
            if (sessionId.isNotBlank() && choices != null && session == null) {
                Text(stringResource(R.string.scheduled_unlisted_session))
            }
            if (checked && sessionId.isBlank()) FieldError(R.string.scheduled_session_error)
        }
        if (choosingSession) {
            if (choices?.isEmpty() == true) item { Text(stringResource(R.string.scheduled_no_sessions)) }
            items(choices.orEmpty(), key = { it.id }) { choice ->
                ScheduledRadio(choice.title, sessionId == choice.id, "scheduled-session-${choice.id}") {
                    sessionId = choice.id
                    choosingSession = false
                }
            }
        }
        item {
            ScheduledTimePicker(date) { local = it.toString() }
            if (checked && pastOnce) FieldError(R.string.scheduled_time_error)
            Column(Modifier.selectableGroup()) {
                listOf(
                    "ONCE" to R.string.reminder_once,
                    "DAILY" to R.string.reminder_daily,
                    "WEEKLY" to R.string.reminder_weekly,
                    "MONTHLY" to R.string.reminder_monthly,
                ).forEach { (value, label) ->
                    ScheduledRadio(stringResource(label), repeat == value, "scheduled-repeat-$value") { repeat = value }
                }
            }
        }
        item {
            TextButton(onClick = { advanced = !advanced }, Modifier.testTag("scheduled-advanced")) {
                Text(stringResource(R.string.scheduled_advanced, zone, runtime))
            }
            if (advanced) {
                OutlinedTextField(
                    zone,
                    { zone = it },
                    Modifier.fillMaxWidth().testTag("scheduled-zone"),
                    label = { Text(stringResource(R.string.reminder_zone)) },
                    isError = checked && validZone == null,
                )
                if (checked && validZone == null) FieldError(R.string.scheduled_zone_error)
                OutlinedTextField(
                    runtime,
                    { runtime = it },
                    Modifier.fillMaxWidth().testTag("scheduled-runtime"),
                    label = { Text(stringResource(R.string.scheduled_runtime)) },
                    isError = checked && budget == null,
                )
                if (checked && budget == null) FieldError(R.string.scheduled_budget_error)
                Text(stringResource(R.string.scheduled_calendar))
                Text(stringResource(R.string.scheduled_limits))
            }
        }
        item {
            Row {
                Checkbox(enabled, { enabled = it }, Modifier.testTag("scheduled-enabled"))
                Text(stringResource(R.string.scheduled_enable))
            }
            Button(
                onClick = {
                    checked = true
                    if (budget == null || validZone == null) advanced = true
                    val choiceCount = if (choosingSession) choices.orEmpty().size else 0
                    val invalidItem =
                        when {
                            title.isBlank() || prompt.isBlank() || sessionId.isBlank() -> 0
                            pastOnce -> choiceCount + 1
                            budget == null || validZone == null -> choiceCount + 2
                            else -> null
                        }
                    if (invalidItem != null) {
                        scope.launch { editorState.scrollToItem(invalidItem) }
                        return@Button
                    }
                    busy = true
                    error = false
                    scope.launch {
                        scheduledUiAction({ error = true }) {
                            val draft =
                                ScheduledAgentRule(
                                    id,
                                    title,
                                    prompt,
                                    "",
                                    "",
                                    sessionId,
                                    local.replace(' ', 'T'),
                                    zone,
                                    repeat,
                                    revision = original?.revision ?: 1,
                                    enabled = enabled,
                                )
                            prepared = service.prepare(draft, requireNotNull(budget))
                        }
                        busy = false
                    }
                },
                enabled = !busy,
                modifier = Modifier.testTag("scheduled-review"),
            ) { Text(stringResource(R.string.scheduled_review)) }
        }
    }
    prepared?.let { preview ->
        AlertDialog(
            onDismissRequest = { if (!busy) prepared = null },
            title = { Text(stringResource(R.string.scheduled_review)) },
            text = {
                LazyColumn {
                    item {
                        Text(preview.rule.title)
                        Text(preview.rule.prompt)
                        ScheduledCalendarSummary(preview.rule)
                        ScheduledScopePreview(preview.scope)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !busy, modifier = Modifier.testTag("scheduled-confirm"), onClick = {
                    busy = true
                    error = false
                    scope.launch {
                        scheduledUiAction({ error = true }) {
                            service.save(preview)
                            onBack()
                        }
                        prepared = null
                        busy = false
                    }
                }) {
                    val label =
                        if (preview.rule.enabled) R.string.scheduled_save_enabled else R.string.scheduled_save_only
                    Text(stringResource(label))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !busy,
                    onClick = { prepared = null },
                ) { Text(stringResource(SharedR.string.common_cancel)) }
            },
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun FieldError(message: Int) {
    Text(
        stringResource(message),
        Modifier.testTag("scheduled-field-error-$message"),
        color = MaterialTheme.colorScheme.error,
    )
}

@Composable
@Suppress("FunctionName")
private fun ScheduledRadio(
    label: String,
    selected: Boolean,
    tag: String,
    choose: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(
                selected,
                role = Role.RadioButton,
                onClick = choose,
            ).testTag(tag)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}

@Composable
@Suppress("FunctionName")
private fun ScheduledTimePicker(
    date: LocalDateTime,
    update: (LocalDateTime) -> Unit,
) {
    val context = LocalContext.current
    Row {
        TextButton(onClick = {
            DatePickerDialog(context, { _, year, month, day ->
                update(
                    java.time.LocalDate
                        .of(year, month + 1, day)
                        .atTime(date.toLocalTime()),
                )
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }, modifier = Modifier.testTag("scheduled-date")) {
            Text("${stringResource(R.string.reminder_pick_date)} · ${date.toLocalDate()}")
        }
        TextButton(onClick = {
            TimePickerDialog(context, { _, hour, minute ->
                update(date.toLocalDate().atTime(hour, minute))
            }, date.hour, date.minute, DateFormat.is24HourFormat(context)).show()
        }, modifier = Modifier.testTag("scheduled-time")) {
            Text("${stringResource(R.string.reminder_pick_time)} · ${date.toLocalTime()}")
        }
    }
}

private fun defaultScheduledTime(): String =
    LocalDateTime
        .now()
        .plusHours(1)
        .withSecond(0)
        .withNano(0)
        .toString()
