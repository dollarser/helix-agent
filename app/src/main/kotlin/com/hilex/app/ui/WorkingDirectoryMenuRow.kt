package com.hilex.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.helix.core.workspace.FileScopePath
import com.helix.feature.conversation.presentation.ConversationMenuRow
import com.hilex.app.R
import com.hilex.app.files.FileManagerService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
@Suppress("FunctionName")
internal fun WorkingDirectoryMenuRow(
    files: FileManagerService,
    reference: String,
    open: (FileScopePath) -> Unit,
) {
    val path = remember(reference) { FileScopePath.fromModelReference(reference) }
    var label by remember(files, path) { mutableStateOf<String?>(null) }
    var loaded by remember(files, path) { mutableStateOf(false) }
    LaunchedEffect(files, path) {
        label =
            try {
                withContext(Dispatchers.IO) { files.directoryMenuLabel(path) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        loaded = true
    }
    ConversationMenuRow(
        stringResource(R.string.chat_open_working_directory),
        { open(path) },
        Modifier.testTag("chat-working-directory-open"),
        supporting =
            if (loaded && label == null) {
                stringResource(R.string.workspace_unavailable)
            } else {
                label
            },
        enabled = label != null,
    )
}

private fun FileManagerService.directoryMenuLabel(path: FileScopePath): String? {
    val sources = sources()
    val source = sources.firstOrNull { it.scopeId == path.scopeId && it.available } ?: return null
    val root = source.registeredRoot
    return path.relativePath.takeIf(String::isNotEmpty)
        ?: root?.relativePath?.takeIf(String::isNotEmpty)
        ?: sources.firstOrNull { it.scopeId == root?.scopeId }?.displayName
        ?: source.displayName
}
