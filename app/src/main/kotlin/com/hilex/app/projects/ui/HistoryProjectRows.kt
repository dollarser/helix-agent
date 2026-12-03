package com.hilex.app.projects.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.helix.feature.conversation.R as ChatR

@Composable
@Suppress("FunctionName")
internal fun HistorySectionHeading(
    title: String,
    action: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        action()
    }
}

@Composable
@Suppress("FunctionName")
internal fun HistoryProjectRow(
    name: String,
    tag: String,
    open: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(
                min = 48.dp,
            ).testTag(tag)
            .clickable(onClick = open)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_files_folder),
            null,
            Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
@Suppress("FunctionName")
internal fun HistoryCreateButton(
    label: Int,
    tag: String,
    enabled: Boolean,
    click: () -> Unit,
) {
    IconButton(click, Modifier.testTag(tag), enabled = enabled) {
        Icon(painterResource(R.drawable.ic_drawer_new), stringResource(label))
    }
}

@Composable
@Suppress("FunctionName")
internal fun HistoryCreateMenu(
    busy: Boolean,
    newChat: () -> Unit,
    unassigned: () -> Unit,
    project: (() -> Unit)?,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        HistoryCreateButton(R.string.history_create, "history-create", !busy) { expanded = true }
        DropdownMenu(expanded, { expanded = false }) {
            @Composable
            fun Entry(
                label: Int,
                tag: String,
                action: () -> Unit,
            ) {
                DropdownMenuItem({ Text(stringResource(label)) }, {
                    expanded = false
                    action()
                }, Modifier.testTag(tag))
            }
            Entry(ChatR.string.chat_new_session, "history-new-chat", newChat)
            Entry(R.string.history_new_unassigned, "history-new-in-group", unassigned)
            project?.let { Entry(R.string.project_create, "history-create-project", it) }
        }
    }
}
