package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.application.MessageEditSnapshot
import com.hilex.feature.conversation.input.ChatSubmission
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.feature.conversation.presentation.ChatScreenState
import kotlinx.coroutines.launch
import java.util.UUID
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "LongMethod")
internal fun MessageEditDialog(
    service: ChatService,
    sessionId: String,
    messageId: String,
    screen: ChatScreenState,
    onClose: () -> Unit,
) {
    var snapshot by remember(sessionId, messageId) { mutableStateOf<MessageEditSnapshot?>(null) }
    var text by rememberSaveable(sessionId, messageId) { mutableStateOf("") }
    var initialized by rememberSaveable(sessionId, messageId) { mutableStateOf(false) }
    var version by rememberSaveable(sessionId, messageId) { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val busy = screen.isSending || screen.pendingDisclosure != null
    LaunchedEffect(sessionId, messageId) {
        snapshot = service.prepareMessageEdit(sessionId, messageId).await()
        val loaded = snapshot
        if (loaded == null) {
            error = R.string.message_edit_unavailable
        } else if (!initialized) {
            text = loaded.text
            version = loaded.contentVersion
            initialized = true
        }
    }
    val editorReady = snapshot != null && !submitting
    val canSubmit = editorReady && !busy && text.isNotBlank()
    AlertDialog(
        onDismissRequest = { if (!submitting) onClose() },
        title = { Text(stringResource(R.string.message_edit_title)) },
        text = {
            Column {
                Text(stringResource(R.string.message_edit_note))
                if (snapshot?.hasBoundMaterials == true) Text(stringResource(R.string.message_edit_materials))
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    enabled = editorReady,
                    modifier = Modifier.fillMaxWidth().testTag("message-edit-input"),
                    minLines = 3,
                    maxLines = 8,
                )
                MessageEditFeedback(busy, error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                modifier = Modifier.testTag("message_edit_resend"),
                onClick = {
                    if (submitting) return@TextButton
                    submitting = true
                    val request =
                        ChatSubmission(
                            sessionId,
                            0,
                            UUID.randomUUID().toString(),
                            text,
                            revisedMessageId = messageId,
                            revisionContentVersion = version.orEmpty(),
                        )
                    scope.launch {
                        try {
                            val reason = resendError(service.sendSubmission(request).await().outcome)
                            if (reason == null) {
                                onClose()
                            } else {
                                error = reason
                            }
                        } finally {
                            submitting = false
                        }
                    }
                },
            ) { Text(stringResource(R.string.message_edit_resend)) }
        },
        dismissButton = {
            TextButton(
                enabled = !submitting,
                onClick = onClose,
                modifier = Modifier.testTag("message-edit-cancel"),
            ) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}

@Composable
@Suppress("FunctionName")
private fun MessageEditFeedback(
    busy: Boolean,
    error: Int?,
) {
    if (busy) Text(stringResource(R.string.message_edit_busy))
    error?.let {
        Text(stringResource(it), color = androidx.compose.material3.MaterialTheme.colorScheme.error)
    }
}

private fun resendError(outcome: ChatSubmissionOutcome): Int? =
    when (outcome) {
        is ChatSubmissionOutcome.Accepted, ChatSubmissionOutcome.PendingConfirmation -> {
            null
        }

        is ChatSubmissionOutcome.Enqueued -> {
            R.string.message_edit_resend_failed
        }

        is ChatSubmissionOutcome.Rejected -> {
            when (outcome.reason) {
                "REVISION_TARGET_CHANGED" -> R.string.message_edit_conflict
                "REVISION_SESSION_BUSY" -> R.string.message_edit_busy
                else -> R.string.message_edit_resend_failed
            }
        }
    }
