package com.hilex.app.projects.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.core.storage.entity.ProjectEntity
import com.hilex.feature.conversation.R as ChatR
import com.hilex.ui.shared.R as SharedR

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
    project: ProjectEntity,
    tag: String,
    expanded: Boolean,
    open: () -> Unit,
    settings: () -> Unit,
    create: (() -> Unit)?,
    enabled: Boolean,
) {
    val id = project.id
    val name = project.name + if (project.archivedAt != null) stringResource(ChatR.string.chat_archived_suffix) else ""
    val state = stringResource(if (expanded) R.string.history_expanded else R.string.history_collapsed)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(
                min = 48.dp,
            ).testTag(tag)
            .semantics { stateDescription = state }
            .clickable(onClick = open)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            painterResource(R.drawable.ic_drawer_chevron),
            null,
            Modifier.size(18.dp).rotate(if (expanded) 90f else 0f),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(
            name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(settings, Modifier.testTag("history-project-settings-$id"), enabled = enabled) {
            Icon(
                painterResource(R.drawable.ic_drawer_settings),
                stringResource(R.string.history_project_settings, name),
            )
        }
        if (create != null) {
            IconButton(create, Modifier.testTag("history-project-new-$id"), enabled = enabled) {
                Icon(
                    painterResource(SharedR.drawable.ic_composer_add),
                    stringResource(R.string.history_new_in_project, name),
                )
            }
        }
    }
}
