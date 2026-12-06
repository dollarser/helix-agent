package com.hilex.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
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
import androidx.core.content.FileProvider
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import com.hilex.core.workspace.FileScopePath
import com.hilex.feature.conversation.application.ChatService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-selected destination only. Staging never sends a message or grants tool access. */
class FileConversationHandoff(
    val chat: ChatService,
    val onOpen: (String) -> Unit,
) {
    suspend fun attach(
        uri: String,
        expectedSessionId: String?,
        newConversation: Boolean,
        admit: () -> Boolean = { true },
    ): Boolean {
        val target = chat.attachFileToConversation(uri, expectedSessionId, newConversation, admit)
        return target?.let {
            onOpen(it)
            true
        } ?: false
    }
}

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught") // Local failure is visible; cancellation is not failure.
internal fun FileConversationActions(
    path: FileScopePath,
    files: FileManagerService,
    handoff: FileConversationHandoff,
) {
    val context = LocalContext.current
    val chatScreen by handoff.chat.screen.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var busy by remember(path) { mutableStateOf(false) }
    var failed by remember(path) { mutableStateOf(false) }

    fun attach(newConversation: Boolean) {
        if (busy) return
        val expected = handoff.chat.screen.value.openSessionId
        val completion = lifecycle.navigationCompletion { handoff.chat.screen.value.openSessionId == expected }
        busy = true
        failed = false
        scope.launch {
            try {
                val uri =
                    withContext(Dispatchers.IO) {
                        val file = files.realFileFor(path.scopeId, path.relativePath)
                        FileProvider
                            .getUriForFile(
                                context,
                                "${context.packageName}.fileprovider",
                                file,
                                path.name,
                            ).toString()
                    }
                failed = !handoff.attach(uri, expected, newConversation) { completion.complete {} }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                completion.invalidate()
                busy = false
            }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.files_chat_attachment_detail), style = MaterialTheme.typography.bodySmall)
        if (chatScreen.openSessionId != null) {
            TextButton({ attach(false) }, enabled = !busy, modifier = Modifier.testTag("files-chat-current")) {
                Text(stringResource(R.string.files_chat_current))
            }
        }
        TextButton({ attach(true) }, enabled = !busy, modifier = Modifier.testTag("files-chat-new")) {
            Text(stringResource(R.string.files_chat_new))
        }
        if (failed) Text(stringResource(R.string.files_chat_failed))
    }
}
