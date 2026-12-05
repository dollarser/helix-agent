package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.presentation.ApprovalCardState
import com.hilex.feature.conversation.presentation.ConversationEntry
import com.hilex.feature.conversation.presentation.MessagePresentation
import com.hilex.feature.conversation.presentation.MessageUi
import com.hilex.ui.shared.highlightAnnotatedString
import com.hilex.ui.shared.R as SharedR

private const val MESSAGE_COPY_FEEDBACK_MS = 1500L

@Composable
@Suppress("FunctionName")
fun CopyTextButton(
    text: String,
    tag: String,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(MESSAGE_COPY_FEEDBACK_MS)
            copied = false
        }
    }

    IconButton(
        onClick = {
            clipboard.setText(AnnotatedString(text))
            copied = true
        },
        enabled = text.isNotEmpty(),
        modifier = Modifier.size(48.dp).testTag(tag),
    ) {
        val iconRes = if (copied) SharedR.drawable.ic_check else SharedR.drawable.ic_chat_copy
        val descRes = if (copied) SharedR.string.code_copied else R.string.chat_copy_all
        val tint = if (copied) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        Icon(
            painterResource(iconRes),
            stringResource(descRes),
            tint = tint,
        )
    }
}

@Composable
@Suppress("FunctionName", "LongMethod", "LongParameterList") // Message content and optional owner actions.
fun MessageRow(
    message: MessageUi,
    onFork: ((String) -> Unit)? = null,
    onEdit: ((String) -> Unit)? = null,
    onRegenerate: ((String) -> Unit)? = null,
    onSaveReply: ((String) -> Unit)? = null,
    onOpenTaskResult: ((String) -> Unit)? = null,
    searchQuery: String? = null,
    isCurrentMatch: Boolean = false,
    readAloud: Boolean = true,
    readAloudAction: @Composable () -> Unit = {},
    imageContent: @Composable () -> Unit = {},
    referenceContent: @Composable (MessageUi) -> Unit = {},
    onViewMetrics: ((String) -> Unit)? = null,
    onOpenTurnLog: ((String) -> Unit)? = null,
) {
    val isUser = message.role == "user"
    var actionsVisible by remember(message.id) { mutableStateOf(false) }
    val actionsView = remember(message.id) { BringIntoViewRequester() }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = if (isUser) 2.dp else 0.dp)
            .testTag(if (isUser) "chat-message-user" else "chat-message-assistant"),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(if (isUser) 0.88f else 1f),
            horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        ) {
            Surface(
                onClick = { actionsVisible = !actionsVisible },
                shape = RoundedCornerShape(20.dp),
                color =
                    if (isUser) {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    } else if (message.presentation != MessagePresentation.NORMAL) {
                        Color.Transparent
                    } else {
                        Color.Transparent
                    },
                border =
                    if (isCurrentMatch) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        null
                    },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("chat-message-toggle-${message.id}"),
            ) {
                Column {
                    imageContent()
                    MessageHistoryNotice(message)
                    referenceContent(message)
                    val bodyModifier =
                        Modifier
                            .testTag("chat-message-body-${message.id}")
                            .padding(
                                horizontal = 12.dp,
                                vertical = if (isUser) 8.dp else 4.dp,
                            )
                    SelectionContainer {
                        if (!isUser) {
                            AssistantMessageBody(message, bodyModifier, searchQuery, isCurrentMatch)
                        } else {
                            val highlightStyle =
                                SpanStyle(
                                    background = MaterialTheme.colorScheme.primaryContainer,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    fontWeight = FontWeight.Bold,
                                )
                            val annotated =
                                if (!searchQuery.isNullOrBlank()) {
                                    highlightAnnotatedString(
                                        AnnotatedString(message.content),
                                        searchQuery,
                                        highlightStyle,
                                    )
                                } else {
                                    AnnotatedString(message.content)
                                }
                            Text(
                                text = annotated,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = bodyModifier,
                            )
                        }
                    }
                }
            }
            MessageInterruptionNotice(message, onOpenTaskResult)
            if (actionsVisible) {
                LaunchedEffect(message.id) {
                    androidx.compose.runtime.withFrameNanos { }
                    actionsView.bringIntoView()
                }
                MessageActionRow(
                    message = message,
                    isUser = isUser,
                    onFork = onFork?.takeUnless { isUser },
                    onEdit = onEdit,
                    onRegenerate = onRegenerate,
                    readAloud = readAloud,
                    readAloudAction = readAloudAction,
                    onSaveReply = onSaveReply,
                    onViewMetrics = onViewMetrics,
                    onOpenTurnLog = onOpenTurnLog,
                    modifier =
                        Modifier
                            .bringIntoViewRequester(
                                actionsView,
                            ).testTag("chat-message-actions-${message.id}"),
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun TurnLogAction(
    message: MessageUi,
    open: ((String) -> Unit)?,
) {
    val turnId = message.turnId ?: return
    if (open == null) return
    IconButton(
        onClick = { open(turnId) },
        modifier = Modifier.size(48.dp).testTag("chat-turn-log-${message.id}"),
    ) {
        Icon(painterResource(SharedR.drawable.ic_files_search), stringResource(R.string.chat_open_turn_log))
    }
}

@Composable
@Suppress("FunctionName", "LongParameterList")
private fun MessageActionRow(
    message: MessageUi,
    isUser: Boolean,
    onFork: ((String) -> Unit)?,
    onEdit: ((String) -> Unit)?,
    onRegenerate: ((String) -> Unit)?,
    readAloud: Boolean,
    readAloudAction: @Composable () -> Unit,
    onSaveReply: ((String) -> Unit)?,
    onViewMetrics: ((String) -> Unit)?,
    onOpenTurnLog: ((String) -> Unit)?,
    modifier: Modifier,
) {
    val metrics = onViewMetrics
    FlowRow(modifier) {
        CopyTextButton(message.content, "chat-copy-${message.id}")
        TurnLogAction(message, onOpenTurnLog)
        if (!isUser && message.turnId != null && metrics != null) {
            IconButton(
                onClick = { metrics(message.id) },
                modifier = Modifier.size(48.dp).testTag("message-metrics-${message.id}"),
            ) {
                Icon(painterResource(SharedR.drawable.ic_drawer_tasks), stringResource(R.string.run_metrics_title))
            }
        }
        if (!isUser && onSaveReply != null) {
            IconButton(
                onClick = { onSaveReply(message.id) },
                modifier = Modifier.size(48.dp).testTag("chat-save-note-${message.id}"),
            ) {
                Icon(painterResource(SharedR.drawable.ic_files_document), stringResource(R.string.knowledge_save_reply))
            }
        }
        if (readAloud && message.role == "assistant" && message.presentation == MessagePresentation.NORMAL) {
            readAloudAction()
        }
        if (isUser && onEdit != null) {
            IconButton(
                onClick = { onEdit(message.id) },
                modifier = Modifier.size(48.dp).testTag("chat-edit-${message.id}"),
            ) {
                Icon(
                    painterResource(R.drawable.ic_chat_edit),
                    stringResource(R.string.message_edit_action),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!isUser && onRegenerate != null) {
            IconButton(
                onClick = { onRegenerate(message.id) },
                modifier = Modifier.size(48.dp).testTag("chat-regenerate-${message.id}"),
            ) {
                Icon(painterResource(R.drawable.ic_chat_regenerate), stringResource(R.string.chat_regenerate_action))
            }
        }
        if (onFork != null) {
            IconButton(
                onClick = { onFork(message.id) },
                modifier = Modifier.size(48.dp).testTag("chat-fork-${message.id}"),
            ) {
                Icon(
                    painterResource(R.drawable.ic_chat_fork),
                    stringResource(R.string.session_fork_action),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
fun TurnOperations(
    entry: ConversationEntry,
    intents: ConversationIntents,
    activeCallId: String? = null,
) {
    if (entry.tools.isEmpty() && entry.recoveries.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag("turn-operations-${entry.key}")) {
        entry.tools.forEach {
            androidx.compose.runtime.key(it.turnId, it.callId) {
                ToolTimelineItem(
                    row = it,
                    intents = intents,
                    isCurrentMatch = it.timelineKey == activeCallId,
                )
            }
        }
        if (entry.recoveries.isNotEmpty()) {
            entry.recoveries.forEach {
                SubscriptionRecoveryActions(it, intents.onInspectSubscription, intents.onRecoverSubscriptionResult)
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun MessageHistoryNotice(message: MessageUi) {
    if (message.role != "assistant") return
    val text =
        when (message.historyContext) {
            MessageHistoryContext.CURRENT -> return
            MessageHistoryContext.BEFORE_EDIT -> R.string.message_edit_stale_reply
            MessageHistoryContext.UNAVAILABLE -> R.string.message_edit_history_unavailable
        }
    Text(
        stringResource(text),
        Modifier
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag("message-history-context-${message.id}"),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
