package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.presentation.MessagePresentation
import com.hilex.feature.conversation.presentation.MessageUi
import com.hilex.ui.shared.MarkdownText
import com.hilex.ui.shared.markdownInline

@Composable
@Suppress("FunctionName")
fun AssistantMessageBody(
    message: MessageUi,
    modifier: Modifier,
    searchQuery: String?,
    isCurrentMatch: Boolean,
) {
    val parsed = remember(message.content) { ThinkingParser.parse(message.content) }
    // Provider padding is not content and must not turn a short update into an empty disclosure.
    val body = remember(parsed.text) { parsed.text.trim() }
    val muted = message.presentation != MessagePresentation.NORMAL
    val foldable =
        message.presentation == MessagePresentation.COMPLETED_PROGRESS &&
            body.isNotEmpty() && (body.length > 240 || body.count { it == '\n' } >= 4)
    var expanded by rememberSaveable(message.id) { mutableStateOf(false) }
    val searchReveal =
        isCurrentMatch ||
            (!searchQuery.isNullOrBlank() && message.content.contains(searchQuery, ignoreCase = true))
    val revealed = !foldable || expanded || searchReveal
    Column(Modifier.testTag("message-presentation-${message.id}-${message.presentation.name}")) {
        if (foldable && !searchReveal) ProgressDisclosure(message.id, revealed) { expanded = !revealed }
        if (revealed) {
            parsed.thinking?.let { thinking ->
                ThinkingAccordion(
                    thinking,
                    parsed.isStreaming,
                    message.id,
                    Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
            if (body.isNotEmpty()) {
                MarkdownText(body, modifier, searchQuery, muted = muted)
            }
        } else {
            Text(
                remember(body) { markdownInline(body) },
                modifier,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ProgressDisclosure(
    id: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    DisclosureRow(
        stringResource(R.string.message_progress_label),
        expanded,
        "message-progress-toggle-$id",
        onToggle = onToggle,
    )
}
