@file:Suppress("FunctionName")

package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.app.diagnostics.DiagnosticFilter
import com.hilex.app.diagnostics.DiagnosticReportService
import com.hilex.app.diagnostics.TraceDeliveryAttempt
import com.hilex.app.diagnostics.TraceModelCall
import com.hilex.app.diagnostics.TraceToolCall
import com.hilex.app.diagnostics.TurnTrace
import kotlinx.coroutines.CancellationException
import com.hilex.feature.conversation.R as ConversationR

@Composable
internal fun TurnLogBrowser(
    service: DiagnosticReportService,
    turnId: String,
    dismiss: () -> Unit,
) {
    var revision by remember(service, turnId) { mutableIntStateOf(0) }
    var trace by remember(service, turnId, revision) { mutableStateOf<TurnTrace?>(null) }
    var context by remember(
        service,
        turnId,
        revision,
    ) { mutableStateOf<com.hilex.app.diagnostics.LogTurnContext?>(null) }
    var status by remember(service, turnId, revision) { mutableIntStateOf(R.string.command_output_loading) }
    LaunchedEffect(service, turnId, revision) {
        try {
            context = service.logTurnContext(turnId)
            trace = service.turnTrace(turnId)
            status = R.string.turn_log_missing
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            status = R.string.turn_log_error
        }
    }
    LogBrowserFrame(
        dismiss,
        secondaryAction = {
            TextButton({ revision++ }, enabled = trace != null || status != R.string.command_output_loading) {
                Text(stringResource(R.string.files_refresh))
            }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            context?.let {
                val title = it.session.title.ifBlank { stringResource(R.string.reference_untitled) }
                Text(
                    title + " · " + stringResource(R.string.session_log_turn, it.number),
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                it.turn.summary?.let { summary ->
                    Text(summary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            Text(stringResource(R.string.turn_log_identity, turnId), style = MaterialTheme.typography.bodySmall)
            val current = trace
            EventBrowserList(
                service,
                DiagnosticFilter(turnId = turnId),
                Modifier.fillMaxWidth().heightIn(max = 440.dp).testTag("turn-log-list"),
                refresh = revision,
            ) {
                item {
                    Text(
                        stringResource(R.string.log_history_evidence),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                if (current == null) item { LogReadStatus(status, turnId, revision) } else turnCalls(current)
            }
        }
    }
}

private fun LazyListScope.turnCalls(trace: TurnTrace) {
    val toolsByModel = trace.toolCalls.groupBy { it.modelCallId }
    val numbers = trace.modelCalls.mapIndexed { index, call -> call.id to index + 1 }.toMap()
    val unlinked = trace.toolCalls.filter { it.modelCallId !in numbers }
    if (trace.modelCalls.isEmpty() && unlinked.isEmpty()) item { Text(stringResource(R.string.turn_log_empty)) }
    trace.modelCalls.forEachIndexed { index, model ->
        item(key = "model-${model.id}") { ModelCallRow(model, index + 1) }
        items(toolsByModel[model.id].orEmpty(), key = { "tool-${it.id}" }) { ToolCallRow(it, numbers) }
    }
    if (unlinked.isNotEmpty()) item { Text(stringResource(R.string.turn_log_unlinked)) }
    items(unlinked, key = { "tool-${it.id}" }) { ToolCallRow(it, numbers) }
}

@Composable
private fun ModelCallRow(
    call: TraceModelCall,
    number: Int,
) {
    Column(Modifier.fillMaxWidth().testTag("turn-log-model-${call.id}")) {
        HorizontalDivider()
        Text(stringResource(R.string.turn_log_model, number), style = MaterialTheme.typography.titleSmall)
        call.model?.let { Text(it) }
        Text(
            when (call.state) {
                "RUNNING" -> stringResource(ConversationR.string.tool_state_running)
                "COMPLETED" -> stringResource(ConversationR.string.tool_state_completed)
                "FAILED" -> stringResource(ConversationR.string.tool_state_failed)
                "CANCELLED" -> stringResource(ConversationR.string.tool_state_cancelled)
                else -> call.state
            },
        )
        call.settledAt?.takeIf { call.createdAt > 0 && it >= call.createdAt }?.let {
            TraceDuration(R.string.turn_log_elapsed, it - call.createdAt)
        }
        call.inputTokens?.let { Text(stringResource(R.string.turn_log_input_tokens, it)) }
        call.outputTokens?.let { Text(stringResource(R.string.turn_log_output_tokens, it)) }
        call.deliveries.forEach { DeliveryAttemptRow(it) }
    }
}

@Composable
private fun DeliveryAttemptRow(attempt: TraceDeliveryAttempt) {
    val label =
        when (attempt.stage) {
            "BODY_WRITTEN" -> R.string.turn_log_delivery_written
            "ENCODED" -> R.string.turn_log_delivery_encoded
            else -> R.string.turn_log_delivery_compiled
        }
    Text(stringResource(label, attempt.attempt), style = MaterialTheme.typography.labelLarge)
    attempt.results.forEach { result ->
        val forms =
            buildList {
                add(
                    if (result.text ==
                        "INLINE"
                    ) {
                        stringResource(R.string.turn_log_delivery_inline)
                    } else {
                        stringResource(R.string.turn_log_delivery_preview, result.text)
                    },
                )
                if (result.images > 0) add(stringResource(R.string.turn_log_delivery_images, result.images))
                result.omitted?.let { add(stringResource(R.string.turn_log_delivery_omitted, it)) }
            }
        Text("${result.position}. ${result.tool} · ${forms.joinToString(" · ")}")
    }
    if (attempt.other > 0) Text(stringResource(R.string.turn_log_delivery_more, attempt.other))
}

@Composable
private fun ToolCallRow(
    call: TraceToolCall,
    modelNumbers: Map<String, Int>,
) {
    Column(Modifier.fillMaxWidth().testTag("turn-log-tool-${call.id}")) {
        Text(stringResource(R.string.turn_log_tool, call.name), style = MaterialTheme.typography.labelLarge)
        Text(stringResource(commandStateTextRes(call.state)))
        modelNumbers[call.resultReferencedByModelCallId]?.let {
            Text(stringResource(R.string.turn_log_referenced, it), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TraceDuration(
    label: Int,
    millis: Long?,
) {
    millis?.let { Text(stringResource(label, stringResource(R.string.turn_log_millis, it))) }
}
