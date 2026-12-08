package com.hilex.app.reminder

import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hilex.app.R
import com.hilex.core.model.ReminderRepeat
import com.hilex.core.storage.reminder.LocalReminder
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
@Suppress("FunctionName", "LongMethod") // One list/detail screen; actions stay in the service.
fun ReminderScreen(
    service: ReminderService,
    providers: com.hilex.app.provider.ProviderService? = null,
    scheduled: com.hilex.app.scheduled.ScheduledAgentService? = null,
    onOpenResult: (com.hilex.feature.conversation.application.ConversationTurnLocation) -> Unit = {},
) {
    val rows by service.items.collectAsStateWithLifecycle(emptyList())
    val request by service.openRequest.collectAsStateWithLifecycle()
    val failed by service.failure.collectAsStateWithLifecycle()
    val owner = requireNotNull(androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current)
    val page = remember(owner) { androidx.lifecycle.ViewModelProvider(owner)[ReminderPageState::class.java] }
    val selected = page.selected
    var editing by page::editing
    var interpreting by page::interpreting
    var scheduling by page::scheduling
    val departure = com.hilex.app.ui.LocalNavigationDeparture.current
    val automation by (
        scheduled?.openRequest ?: remember {
            kotlinx.coroutines.flow.MutableStateFlow<com.hilex.app.scheduled.ScheduledOpenRequest?>(null)
        }
    ).collectAsStateWithLifecycle()
    LaunchedEffect(automation) {
        val pending = automation ?: return@LaunchedEffect
        val open = {
            scheduling = true
            Unit
        }
        if (departure == null) {
            open()
        } else {
            departure.request(
                { scheduled?.openRequest?.value == pending },
                cancelled = {
                    scheduled?.openRequest?.compareAndSet(pending, null)
                    Unit
                },
                navigate = open,
            )
        }
    }
    val requestedRow = rows.firstOrNull { it.id == request }
    LaunchedEffect(request, requestedRow?.id) {
        val id = request ?: return@LaunchedEffect
        val row = requestedRow ?: return@LaunchedEffect
        val open = {
            page.openEditor(row)
            interpreting = false
            scheduling = false
            service.openRequest.compareAndSet(id, null)
            Unit
        }
        if (departure == null) {
            open()
        } else {
            departure.request(
                { service.openRequest.value == id },
                cancelled = { service.openRequest.compareAndSet(id, null) },
                navigate = open,
            )
        }
    }
    if (scheduling && scheduled != null) {
        com.hilex.app.scheduled
            .ScheduledAgentScreen(scheduled, { scheduling = false }, onOpenResult)
    } else if (interpreting) {
        ReminderInterpretScreen(providers, { interpreting = false }) { proposal ->
            page.openEditor(proposal)
            interpreting = false
        }
    } else if (editing) {
        androidx.compose.runtime.key(page.receipt) {
            ReminderEditor(service, selected, page.receipt) { editing = false }
        }
    } else {
        LazyColumn(
            Modifier.padding(16.dp).testTag("reminder-list"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(stringResource(R.string.reminder_title), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(R.string.reminder_limits))
                if (failed) Text(stringResource(R.string.reminder_error))
                Button(onClick = {
                    page.openEditor(null)
                }, Modifier.testTag("reminder-new")) {
                    Text(stringResource(R.string.reminder_new))
                }
                TextButton(onClick = { interpreting = true }, Modifier.testTag("reminder-natural-language")) {
                    Text(stringResource(R.string.reminder_nl_entry))
                }
                if (scheduled !=
                    null
                ) {
                    TextButton(onClick = { scheduling = true }, Modifier.testTag("scheduled-entry")) {
                        Text(stringResource(R.string.scheduled_title))
                    }
                }
            }
            items(rows, key = { it.id }) { row ->
                TextButton(onClick = {
                    page.openEditor(row)
                }, Modifier.testTag("reminder-${row.id}")) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(row.title)
                        Text(reminderTimeLabel(row))
                        Text(reminderStatusLabel(row.state) + " · " + reminderStatusLabel(row.scheduling))
                        if (row.lastOutcome.isNotBlank()) Text(reminderStatusLabel(row.lastOutcome))
                    }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName", "LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught")
// Preserve the editor draft on service failure.
internal fun ReminderEditor(
    service: ReminderService,
    original: LocalReminder?,
    receipt: ReminderService.CommitReceipt? = null,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val editorReceipt = receipt ?: remember(original?.id) { ReminderService.CommitReceipt() }
    val committed by editorReceipt.committed.collectAsStateWithLifecycle()
    val draftId =
        androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
            original?.id?.takeIf { it.isNotBlank() } ?: java.util.UUID
                .randomUUID()
                .toString()
        }
    var title by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(original?.title.orEmpty())
    }
    var body by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(original?.body.orEmpty())
    }
    var enabled by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(original?.localTime?.isNotEmpty() == true)
    }
    var local by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(
            original?.localTime?.takeIf { it.isNotBlank() }
                ?: LocalDateTime
                    .now()
                    .plusHours(1)
                    .withSecond(0)
                    .withNano(0)
                    .toString(),
        )
    }
    var zone by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(original?.zone ?: ZoneId.systemDefault().id)
    }
    var repeat by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(original?.repeat ?: "ONCE")
    }
    var exact by androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
        mutableStateOf(original?.exact ?: false)
    }
    var error by remember { mutableStateOf(false) }
    var committedProjectionFailure by remember { mutableStateOf(false) }
    val reviewedRevision =
        androidx.compose.runtime.saveable.rememberSaveable(original?.id) {
            original?.revision ?: 1L
        }
    val ownCommit = committed?.takeIf { it.id == draftId && it.revision >= reviewedRevision }
    val expectedRevision = ownCommit?.revision ?: reviewedRevision
    val finished = ownCommit != null && ownCommit.state != "ACTIVE"
    var saveAttempted by remember(original?.id) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val history =
        androidx.compose.runtime.key(draftId) {
            remember(service, draftId) { service.events(draftId) }.collectAsStateWithLifecycle(emptyList()).value
        }
    val platform = remember { ReminderPlatform(context) }
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            service.recoverAsync()
        }
    val preview =
        remember(local, zone) {
            try {
                LocalDateTime.parse(local.replace(' ', 'T')).atZone(ZoneId.of(zone)).toString()
            } catch (
                _: java.time.DateTimeException,
            ) {
                null
            }
        }
    // Leaving an editor never saves or arms an unconfirmed reminder.
    BackHandler(enabled = !busy, onBack = onBack)
    val fields = listOf(title, body, enabled.toString(), local, zone, repeat, exact.toString())
    val initialFields =
        androidx.compose.runtime.saveable
            .rememberSaveable(original?.id) { fields }
    com.hilex.app.ui
        .UnsavedNavigationGuard(fields != initialFields, busy, onBack) {
            title = initialFields[0]
            body = initialFields[1]
            enabled = initialFields[2].toBooleanStrict()
            local = initialFields[3]
            zone = initialFields[4]
            repeat = initialFields[5]
            exact = initialFields[6].toBooleanStrict()
        }

    LazyColumn(Modifier.padding(16.dp).testTag("reminder-editor"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.reminder_back_discard)) } }
        if (original != null && original.id.isEmpty()) {
            item {
                Text(
                    stringResource(if (saveAttempted) R.string.reminder_nl_save_check else R.string.reminder_nl_draft),
                    Modifier.testTag("reminder-nl-draft"),
                )
            }
        }
        item {
            OutlinedTextField(
                title,
                { title = it.take(160) },
                Modifier.fillMaxWidth().testTag("reminder-title"),
                label = { Text(stringResource(R.string.reminder_name)) },
            )
        }
        item {
            OutlinedTextField(
                body,
                { body = it.take(20_000) },
                Modifier.fillMaxWidth().testTag("reminder-body"),
                label = { Text(stringResource(R.string.reminder_body)) },
            )
        }
        item {
            Row {
                Checkbox(enabled, { enabled = it }, Modifier.testTag("reminder-timed"))
                Text(stringResource(R.string.reminder_timed))
            }
        }
        if (enabled) {
            item {
                OutlinedTextField(
                    local,
                    { local = it },
                    Modifier.fillMaxWidth().testTag("reminder-local"),
                    label = { Text(stringResource(R.string.reminder_date)) },
                )
            }
            item {
                Row {
                    TextButton(onClick = {
                        val date =
                            runCatching { LocalDateTime.parse(local.replace(' ', 'T')) }
                                .getOrDefault(LocalDateTime.now().plusHours(1))
                        android.app
                            .DatePickerDialog(context, { _, year, month, day ->
                                local =
                                    date
                                        .withDayOfMonth(1)
                                        .withYear(year)
                                        .withMonth(month + 1)
                                        .withDayOfMonth(day)
                                        .toString()
                            }, date.year, date.monthValue - 1, date.dayOfMonth)
                            .show()
                    }) { Text(stringResource(R.string.reminder_pick_date)) }
                    TextButton(onClick = {
                        val date =
                            runCatching { LocalDateTime.parse(local.replace(' ', 'T')) }
                                .getOrDefault(LocalDateTime.now().plusHours(1))
                        android.app
                            .TimePickerDialog(context, { _, hour, minute ->
                                local =
                                    date
                                        .withHour(hour)
                                        .withMinute(minute)
                                        .withSecond(0)
                                        .withNano(0)
                                        .toString()
                            }, date.hour, date.minute, true)
                            .show()
                    }) { Text(stringResource(R.string.reminder_pick_time)) }
                }
            }
            item {
                OutlinedTextField(
                    zone,
                    { zone = it },
                    Modifier.fillMaxWidth().testTag("reminder-zone"),
                    label = { Text(stringResource(R.string.reminder_zone)) },
                )
            }
            items(ReminderRepeat.entries) { value ->
                TextButton(onClick = { repeat = value.name }, Modifier.testTag("reminder-repeat-${value.name}")) {
                    Text((if (repeat == value.name) "✓ " else "") + reminderStatusLabel(value.name))
                }
            }
            item { Text(stringResource(R.string.reminder_repeat_help)) }
            item {
                Row {
                    Checkbox(exact, { exact = it })
                    Text(stringResource(R.string.reminder_exact))
                }
            }
            item {
                Text(stringResource(R.string.reminder_review, preview ?: "?", reminderStatusLabel(repeat)))
            }
            item {
                Text(stringResource(R.string.reminder_permission_help))
                if (!platform.notificationsAllowed()) {
                    TextButton(onClick = {
                        if (Build.VERSION.SDK_INT >=
                            33
                        ) {
                            notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            context.startActivity(
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                            )
                        }
                    }) { Text(stringResource(R.string.reminder_notification_settings)) }
                }
                TextButton(onClick = {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }) { Text(stringResource(R.string.reminder_open_settings)) }
            }
            item {
                if (exact && !platform.exactAllowed()) {
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                "package:${context.packageName}".toUri(),
                            ),
                        )
                    }) { Text(stringResource(R.string.reminder_alarm_settings)) }
                }
            }
        }
        item {
            if (error) Text(stringResource(R.string.reminder_error))
            if (committedProjectionFailure) Text(stringResource(R.string.reminder_saved_projection_failed))
            if (ownCommit != null && !busy && !committedProjectionFailure) {
                Text(stringResource(R.string.reminder_saved_return_interrupted))
            }
            Button(
                onClick = {
                    if (busy) return@Button
                    saveAttempted = true
                    error = false
                    committedProjectionFailure = false
                    busy = true
                    scope.launch {
                        try {
                            val draft =
                                LocalReminder(
                                    draftId,
                                    title.trim(),
                                    body,
                                    if (enabled) LocalDateTime.parse(local.replace(' ', 'T')).toString() else "",
                                    zone,
                                    if (enabled) repeat else "ONCE",
                                    exact,
                                    null,
                                    revision = expectedRevision,
                                )
                            service.save(draft, editorReceipt)
                            onBack()
                        } catch (_: ReminderService.ProjectionFailure) {
                            committedProjectionFailure = true
                            error = false
                        } catch (cancel: kotlinx.coroutines.CancellationException) {
                            throw cancel
                        } catch (_: Exception) {
                            committedProjectionFailure = false
                            error = true
                        } finally {
                            busy = false
                        }
                    }
                },
                enabled = !busy && !finished && title.isNotBlank() && (!enabled || preview != null),
                modifier = Modifier.testTag("reminder-save"),
            ) { Text(stringResource(R.string.reminder_save)) }
            val activeOriginal = original?.takeIf { it.id.isNotBlank() && it.state == "ACTIVE" }
            if (activeOriginal != null && !finished) {
                Row {
                    listOf(false, true).forEach { cancel ->
                        TextButton(
                            onClick = {
                                error = false
                                committedProjectionFailure = false
                                busy = true
                                scope.launch {
                                    try {
                                        if (cancel) {
                                            check(service.cancelById(activeOriginal.id, editorReceipt))
                                        } else {
                                            service.complete(activeOriginal.id, expectedRevision, editorReceipt)
                                        }
                                        onBack()
                                    } catch (_: ReminderService.ProjectionFailure) {
                                        committedProjectionFailure = true
                                        error = false
                                    } catch (cancel: kotlinx.coroutines.CancellationException) {
                                        throw cancel
                                    } catch (_: Exception) {
                                        error = true
                                    } finally {
                                        busy = false
                                    }
                                }
                            },
                            enabled = !busy,
                            modifier =
                                Modifier.testTag(
                                    if (cancel) "reminder-cancel" else "reminder-complete",
                                ),
                        ) {
                            Text(stringResource(if (cancel) R.string.reminder_cancel else R.string.reminder_complete))
                        }
                    }
                }
            }
        }
        items(history) { event ->
            Text(
                java.time.Instant
                    .ofEpochMilli(event.dueAt)
                    .atZone(ZoneId.of(original?.zone ?: ZoneId.systemDefault().id))
                    .toString() +
                    " · " + reminderStatusLabel(event.outcome),
            )
        }
    }
}

@Composable
private fun reminderTimeLabel(row: LocalReminder): String =
    if (row.localTime.isBlank()) {
        stringResource(R.string.reminder_memo)
    } else {
        val at =
            row.nextAt?.let {
                java.time.Instant
                    .ofEpochMilli(it)
                    .atZone(ZoneId.of(row.zone))
            }
        (at?.format(DateTimeFormatter.ISO_ZONED_DATE_TIME) ?: row.localTime + " " + row.zone) +
            " · " + reminderStatusLabel(row.repeat)
    }

@Composable
@Suppress("CyclomaticComplexMethod") // Localized closed status mapping, no execution branches.
internal fun reminderStatusLabel(value: String): String =
    stringResource(
        when (value) {
            "ACTIVE" -> R.string.reminder_active
            "PAUSED" -> R.string.app_backup_task_reconfirm
            "COMPLETED" -> R.string.reminder_done
            "CANCELLED" -> R.string.reminder_cancelled
            "EXACT" -> R.string.reminder_precise
            "APPROXIMATE" -> R.string.reminder_approximate
            "NOTIFICATIONS_OFF", "BLOCKED" -> R.string.reminder_blocked
            "POSTED" -> R.string.reminder_posted
            "MISSED" -> R.string.reminder_missed
            "UNKNOWN", "POSTING" -> R.string.reminder_unknown
            "ONCE" -> R.string.reminder_once
            "DAILY" -> R.string.reminder_daily
            "WEEKLY" -> R.string.reminder_weekly
            "MONTHLY" -> R.string.reminder_monthly
            "MEMO" -> R.string.reminder_memo
            "NONE" -> R.string.reminder_no_pending
            else -> R.string.reminder_pending
        },
    )
