package com.hilex.app.knowledge

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.core.model.TurnState
import com.hilex.core.model.input.KnowledgeReference
import com.hilex.feature.conversation.application.ChatService
import com.hilex.feature.conversation.input.ChatSubmissionOutcome
import com.hilex.feature.conversation.input.KnowledgeDistillation
import com.hilex.feature.conversation.presentation.ChatScreenState
import com.hilex.feature.conversation.presentation.ChatSubmissionErrorMapper
import com.hilex.feature.conversation.presentation.MessageUi
import kotlinx.coroutines.launch

internal suspend fun startKnowledgeDistillation(
    context: Context,
    chat: ChatService,
    reference: KnowledgeReference,
    isCurrent: () -> Boolean,
    openChat: () -> Unit,
): Boolean {
    val session = chat.newProjectDraft(null, chat.screen.value.openSessionId, isCurrent) ?: return false
    val request =
        KnowledgeDistillation.request(
            session,
            context.getString(R.string.knowledge_distill_prompt),
            reference,
        )
    val receipt = chat.sendSubmission(request).await()
    if (receipt.outcome is ChatSubmissionOutcome.Rejected) {
        val reason = (receipt.outcome as ChatSubmissionOutcome.Rejected).reason
        ChatSubmissionErrorMapper.mapReason(reason, context)?.let { chat.showBlockedReason(it) }
    }
    openChat()
    return receipt.outcome !is ChatSubmissionOutcome.Rejected
}

private fun ChatScreenState.isFinalDistilledReply(message: MessageUi): Boolean {
    val completed = turns.any { it.id == message.turnId && it.knowledgeDistillation && it.state == TurnState.COMPLETED }
    if (!completed || message.role != "assistant") return false
    return messages.lastOrNull { it.turnId == message.turnId && it.role == "assistant" }?.id == message.id
}

@Composable
@Suppress("FunctionName")
internal fun KnowledgeDistilledReplyAction(
    screen: ChatScreenState,
    message: MessageUi,
    chat: ChatService,
) {
    val session = screen.openSessionId ?: return
    if (!screen.isFinalDistilledReply(message)) return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busy by remember(message.id) { mutableStateOf(false) }
    TextButton(onClick = {
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    val saved = chat.saveDistilledReply(session, message.id).await()
                    val label = if (saved) R.string.knowledge_distill_saved else R.string.knowledge_management_failed
                    Toast.makeText(context, label, Toast.LENGTH_LONG).show()
                } finally {
                    busy = false
                }
            }
        }
    }, enabled = !busy, modifier = Modifier.testTag("knowledge-save-distilled-${message.id}")) {
        Text(stringResource(R.string.knowledge_save_knowledge))
    }
}
