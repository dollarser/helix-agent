package com.hilex.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hilex.app.R
import com.hilex.app.files.FileManagerService.FileEntry
import com.hilex.app.files.FileSourceKind
import com.hilex.core.workspace.FileScopePath
import com.hilex.ui.shared.BlockPreviewKind
import com.hilex.ui.shared.IndicatedLazyColumn
import com.hilex.ui.shared.InlineDiagramBlock
import com.hilex.ui.shared.indicatedVerticalScroll
import com.hilex.ui.shared.svgFilePreview
import com.hilex.feature.conversation.R as ConversationR
import com.hilex.ui.shared.R as SharedR

/** A full-window viewer that keeps the underlying directory and its scroll state mounted. */
@Composable
@Suppress("FunctionName", "LongMethod")
internal fun FilesScreenState.FilesViewer(
    actions: FilesScreenActions,
    handoff: FileConversationHandoff?,
) {
    val file = openFile?.takeUnless { it.isDirectory } ?: return
    val path = FileScopePath(selectedScopeId, file.relativePath)
    val close = { openFile = null }
    val loaded = preview as? FilePreviewState.Ready
    key(path) {
        var detailsOpen by remember { mutableStateOf(false) }
        Dialog(
            onDismissRequest = close,
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(Modifier.fillMaxSize().testTag("files-preview-dialog")) {
                Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        FileIconButton(
                            R.drawable.ic_user_back,
                            SharedR.string.common_back,
                            "files-preview-close",
                            close,
                        )
                        Text(
                            file.name,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        ViewerActions(file, actions) { detailsOpen = true }
                    }
                    FileTextPageControls(this@FilesViewer)
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        val image = loaded?.image
                        if (image != null) {
                            ViewerImage(image, file.name)
                        } else {
                            ViewerDocument(file, preview, viewerPage, actions)
                        }
                    }
                }
            }
            if (detailsOpen) {
                ViewerDetails(file, path, loaded, actions, handoff) { detailsOpen = false }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ViewerImage(
    image: ImageBitmap,
    name: String,
) {
    var scale by remember(image) { mutableStateOf(1f) }
    var offset by remember(image) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val gestures =
        rememberTransformableState { zoom, pan, _ ->
            scale = (scale * zoom).coerceIn(1f, 5f)
            val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
            val maxX = ((image.width * fit * scale - viewport.width) / 2).coerceAtLeast(0f)
            val maxY = ((image.height * fit * scale - viewport.height) / 2).coerceAtLeast(0f)
            val next = offset + pan
            offset = Offset(next.x.coerceIn(-maxX, maxX), next.y.coerceIn(-maxY, maxY))
        }
    Box(
        Modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged {
                viewport = it
                offset = Offset.Zero
            }.transformable(gestures),
    ) {
        Image(
            bitmap = image,
            contentDescription = name,
            modifier =
                Modifier.fillMaxSize().testTag("files-preview-image").graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                },
        )
    }
}

@Composable
@Suppress("FunctionName")
private fun ViewerDocument(
    file: FileEntry,
    preview: FilePreviewState,
    page: Long,
    actions: FilesScreenActions,
) {
    val loaded = preview as? FilePreviewState.Ready
    val text = loaded?.text
    val diagram =
        text != null && text.length <= 65536 &&
            svgFilePreview(file.name, loaded.info.mimeType, loaded.info.sizeBytes, text)
    SelectableViewerPage(page) {
        IndicatedLazyColumn(
            modifier = Modifier.fillMaxSize().testTag("files-viewer-content"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        ) {
            when {
                diagram -> {
                    item { InlineDiagramBlock(requireNotNull(text), BlockPreviewKind.SVG) }
                }

                text != null -> {
                    val chunks = viewerTextChunks(text)
                    items(chunks.size) { index ->
                        val tag = if (index == 0) "files-preview-text" else "files-text-$index"
                        Text(
                            chunks[index],
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.testTag(tag),
                        )
                    }
                }

                else -> {
                    item { ViewerMessage(preview, actions) }
                }
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ViewerMessage(
    preview: FilePreviewState,
    actions: FilesScreenActions,
) {
    val (message, tag) =
        when (preview) {
            FilePreviewState.Loading -> {
                if (!showLocalLoading(true, actions.state.openFile, actions.state.viewerPage)) return
                actions.str(R.string.egress_loading) to "files-preview-loading"
            }

            is FilePreviewState.Failed -> {
                preview.message to "files-preview-error"
            }

            is FilePreviewState.Ready -> {
                when {
                    preview.imageTooLarge -> {
                        actions.str(R.string.files_image_too_large) to "files-image-too-large"
                    }

                    preview.imageDecodeFailed -> {
                        val message = actions.str(R.string.files_image_unreadable)
                        message to "files-image-unreadable"
                    }

                    else -> {
                        actions.str(R.string.files_no_preview) to "files-preview-none"
                    }
                }
            }
        }
    Text(message, Modifier.testTag(tag))
}

@Composable
@Suppress("FunctionName", "LongMethod")
private fun FilesScreenState.ViewerActions(
    file: FileEntry,
    actions: FilesScreenActions,
    showDetails: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        FileIconButton(SharedR.drawable.ic_chat_more, R.string.files_controls, "files-viewer-actions") {
            expanded = true
        }
        DropdownMenu(expanded, { expanded = false }) {
            val dismiss = { expanded = false }
            ViewerAction(actions.str(R.string.files_viewer_details), "files-action-details", dismiss) {
                showDetails()
            }
            ViewerAction(actions.str(R.string.files_share), "files-action-share", dismiss) {
                actions.share(file)
            }
            if (actions.canCopyToHelix(file.relativePath)) {
                ViewerAction(actions.str(R.string.files_copy_to_helix), "files-copy-to-helix", dismiss) {
                    actions.requestCopyToHelix(file.relativePath)
                }
            }
            if (currentSource.kind == FileSourceKind.WORKSPACE) {
                ViewerAction(actions.str(R.string.files_export), "files-action-export", dismiss) {
                    exportFile = file
                    exportResult = null
                    exportOpen = true
                }
            }
            if (canMutate) {
                ViewerAction(actions.str(R.string.files_rename), "files-action-rename", dismiss) {
                    openFile = null
                    renameTarget = file
                }
                ViewerAction(actions.str(ConversationR.string.files_copy), "files-action-copy", dismiss) {
                    copyMove = CopyMoveTarget(move = false, listOf(file.relativePath))
                }
                ViewerAction(actions.str(R.string.files_move), "files-action-move", dismiss) {
                    copyMove = CopyMoveTarget(move = true, listOf(file.relativePath))
                }
            }
            ViewerAction(actions.str(R.string.files_trash_action), "files-action-trash", dismiss) {
                openFile = null
                actions.requestDelete(listOf(file.relativePath))
            }
        }
    }
}

@Composable
@Suppress("FunctionName")
private fun ViewerAction(
    label: String,
    tag: String,
    dismiss: () -> Unit,
    action: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = {
            dismiss()
            action()
        },
        modifier = Modifier.testTag(tag),
    )
}

@Composable
@Suppress("FunctionName", "LongParameterList")
private fun ViewerDetails(
    file: FileEntry,
    path: FileScopePath,
    loaded: FilePreviewState.Ready?,
    actions: FilesScreenActions,
    handoff: FileConversationHandoff?,
    close: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(file.name) },
        text = {
            Column(
                Modifier.indicatedVerticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                loaded?.info?.let { meta ->
                    Text(actions.str(R.string.files_info_size, formatSize(meta.sizeBytes)))
                    Text(actions.str(R.string.files_info_modified, formatTime(meta.mtimeEpochMillis)))
                    Text(actions.str(R.string.files_info_type, meta.mimeType))
                    val hash = meta.sha256 ?: actions.str(R.string.files_sha_omitted)
                    Text(
                        actions.str(R.string.files_info_sha256, hash),
                        Modifier.testTag("files-info-sha"),
                    )
                }
                FileFavoriteAction(path, false, actions)
                if (handoff != null && loaded != null) FileConversationActions(path, actions.fileManager, handoff)
            }
        },
        confirmButton = {
            TextButton(close, modifier = Modifier.testTag("files-details-close")) {
                Text(actions.str(ConversationR.string.files_close))
            }
        },
    )
}
