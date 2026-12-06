package com.hilex.app.ui

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.hilex.app.R
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.R as ConversationR

/** Display and clipboard text are independent of the identity used by file operations. */
@Composable
@Suppress("FunctionName")
internal fun ScopedPathText(
    reference: String,
    displayName: String? = null,
    fullLabel: String? = null,
    detailsText: String? = null,
) {
    val clipboard = LocalClipboardManager.current
    val path = runCatching { FileScopePath.fromModelReference(reference) }.getOrNull()
    val name = displayName?.takeIf { it.isNotBlank() && it != path?.scopeId } ?: stringResource(R.string.chat_directory)
    val relative = path?.relativePath.orEmpty()
    var details by rememberSaveable(reference) { mutableStateOf(false) }
    val label = fullLabel ?: if (relative.isEmpty()) name else "$name / $relative"
    Text(label)
    val location = detailsText ?: return
    TextButton({ details = !details }) {
        Text(
            stringResource(
                if (details) ConversationR.string.tool_details_hide else R.string.workspace_location_details,
            ),
        )
    }
    if (details) {
        SelectionContainer { Text(location, style = MaterialTheme.typography.bodySmall) }
        TextButton({ clipboard.setText(AnnotatedString(location)) }) {
            Text(stringResource(R.string.workspace_copy_location))
        }
    }
}
