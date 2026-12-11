package com.hilex.app.knowledge

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.core.storage.knowledge.CollectedSource
import com.hilex.ui.shared.R as SharedR

internal val KnowledgeActionShape =
    androidx.compose.foundation.shape
        .RoundedCornerShape(12.dp)

/** Reading and editing share navigation, never a stack of management controls above the text. */
@Composable
@Suppress("FunctionName", "LongParameterList")
internal fun KnowledgeHeader(
    title: String,
    backTag: String,
    onBack: () -> Unit,
    onMore: (() -> Unit)? = null,
    onSave: (() -> Unit)? = null,
    saveEnabled: Boolean = true,
    moreMenu: @Composable () -> Unit = {},
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack, Modifier.testTag(backTag)) {
            Icon(
                painterResource(R.drawable.ic_drawer_chevron),
                stringResource(R.string.knowledge_back),
                Modifier.graphicsLayer { rotationZ = 180f },
            )
        }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (onSave != null) {
            TextButton(onSave, enabled = saveEnabled, modifier = Modifier.testTag("knowledge-note-save")) {
                Text(stringResource(SharedR.string.common_save))
            }
        } else if (onMore != null) {
            androidx.compose.foundation.layout.Box {
                IconButton(onMore, Modifier.testTag("knowledge-note-management")) {
                    Icon(painterResource(SharedR.drawable.ic_more_vertical), stringResource(R.string.knowledge_more))
                }
                moreMenu()
            }
        }
    }
}

internal fun knowledgeDate(epoch: Long): String =
    java.text.DateFormat
        .getDateInstance(java.text.DateFormat.MEDIUM)
        .format(java.util.Date(epoch))

@Composable
@Suppress("FunctionName")
internal fun KnowledgeEditButton(
    onEdit: () -> Unit,
    tag: String,
) {
    androidx.compose.material3.FilledTonalButton(
        onEdit,
        modifier = Modifier.testTag(tag),
        shape = KnowledgeActionShape,
    ) {
        Text(stringResource(R.string.knowledge_edit_mode))
    }
}

@Composable
@Suppress("FunctionName")
internal fun KnowledgeLeaveDialog(
    saveEnabled: Boolean,
    onSave: () -> Unit,
    onDiscard: () -> Unit,
    onCancel: () -> Unit,
) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.knowledge_unsaved)) },
        confirmButton = {
            TextButton(onSave, enabled = saveEnabled) { Text(stringResource(R.string.knowledge_save_draft_back)) }
        },
        dismissButton = {
            androidx.compose.foundation.layout.FlowRow {
                TextButton(onDiscard) { Text(stringResource(SharedR.string.common_discard_edit)) }
                TextButton(onCancel) { Text(stringResource(R.string.knowledge_keep_editing)) }
            }
        },
    )
}

@Composable
internal fun knowledgeStatus(item: CollectedSource): String =
    stringResource(
        when (item.state) {
            "READY" -> R.string.knowledge_ready
            "DELETING" -> R.string.knowledge_deleting
            "IMPORTING", "QUEUED", "EXTRACTING" -> R.string.knowledge_processing
            "INCOMPLETE" -> knowledgeIncompleteStatus(item)
            "FAILED" -> R.string.knowledge_failed
            else -> R.string.knowledge_incomplete
        },
    )

internal fun knowledgeIncompleteStatus(item: CollectedSource): Int {
    val reasons = item.detail.split(',')
    return when {
        "x-post-refresh-incomplete" in reasons -> R.string.knowledge_post_refresh_incomplete
        "x-post-video-too-large" in reasons -> R.string.knowledge_post_video_too_large
        "x-post-video-unavailable" in reasons -> R.string.knowledge_post_video_unavailable
        "x-post-media-incomplete" in reasons -> R.string.knowledge_post_media_incomplete
        "x-post-photos-incomplete" in reasons -> R.string.knowledge_post_photos_incomplete
        else -> R.string.knowledge_incomplete
    }
}
