package com.helix.feature.conversation.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.helix.feature.conversation.R
import com.helix.feature.conversation.input.PendingInputView
import com.helix.ui.shared.indicatedVerticalScroll
import com.helix.feature.conversation.R as ConversationR
import com.helix.ui.shared.R as SharedR

/** A compact single-line preview per queued input; actions retain the displayed input identity. */
@Composable
@Suppress("FunctionName", "LongParameterList")
fun SessionInputQueuePreview(
    records: List<PendingInputView>,
    previews: Map<String, String>,
    busy: Map<String, Boolean>,
    activeTurnId: String?,
    actions: SessionInputQueueActions,
) {
    if (records.isEmpty()) return
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .heightIn(max = 168.dp)
                .indicatedVerticalScroll(rememberScrollState()),
        ) {
            records.forEach { record ->
                SessionInputPendingRow(
                    record,
                    previews[record.inputId],
                    busy[record.inputId] == true,
                    activeTurnId,
                    actions,
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionName", "LongMethod")
private fun SessionInputPendingRow(
    record: PendingInputView,
    preview: String?,
    busy: Boolean,
    activeTurnId: String?,
    actions: SessionInputQueueActions,
) {
    Row(
        Modifier.fillMaxWidth().testTag("session-input-preview-${record.inputId}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            record.delegationSourceSessionId?.let { source ->
                Text(
                    stringResource(R.string.session_input_delegated_from, source),
                    modifier = Modifier.testTag("session-input-origin-${record.inputId}"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            if (record.knowledgeReferences.isNotEmpty()) {
                Text(
                    record.knowledgeReferences.joinToString(" · ") { it.title },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            Text(
                preview
                    .orEmpty()
                    .replace('\n', ' ')
                    .replace('\r', ' ')
                    .ifBlank { stringResource(R.string.session_input_attachment_message) },
                modifier = Modifier.testTag("session-input-preview-text-${record.inputId}"),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (record.needsAttention) {
                Text(
                    stringResource(
                        if (record.blockedReason == "INPUT_CONFIGURATION_CHANGED") {
                            R.string.session_input_parked_configuration
                        } else {
                            record.blockedReason?.let(ChatSubmissionErrorMapper::stringResFor)
                                ?: ConversationR.string.session_input_needs_attention
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (record.canEdit) {
            IconButton(
                onClick = { actions.edit(record) },
                enabled = !busy,
                modifier = Modifier.testTag("session-input-edit-action-${record.inputId}"),
            ) {
                Icon(painterResource(ConversationR.drawable.ic_chat_edit), stringResource(R.string.session_input_edit))
            }
        }
        IconButton(
            onClick = { actions.delete(record) },
            enabled = !busy,
            modifier = Modifier.testTag("session-input-delete-${record.inputId}"),
        ) {
            Icon(painterResource(SharedR.drawable.ic_close), stringResource(R.string.session_input_delete))
        }
        if (record.delegationSourceSessionId == null || record.needsAttention) {
            IconButton(
                onClick = { actions.send(record, activeTurnId) },
                enabled = !busy && record.canSend,
                modifier = Modifier.testTag("session-input-send-now-${record.inputId}"),
            ) {
                Icon(
                    painterResource(ConversationR.drawable.ic_composer_send),
                    stringResource(R.string.session_input_send_now),
                )
            }
        }
    }
}
