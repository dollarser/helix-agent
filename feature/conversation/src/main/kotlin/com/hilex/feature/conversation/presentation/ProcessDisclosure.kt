package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.feature.conversation.R
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
internal fun LiveProcessDisclosure(
    row: ConversationRow.LiveProcess,
    onToggle: () -> Unit,
) {
    val title = turnProgressText(row.state, false, row.entry.tools) ?: return
    val activity = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (row.hasDetails) {
        DisclosureRow(title, row.expanded, row.key, activity, onToggle)
    } else {
        Text(
            title,
            activity.testTag(row.key).padding(horizontal = 12.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
@Suppress("FunctionName")
internal fun ProcessDisclosure(
    row: ConversationRow.Process,
    onToggle: () -> Unit,
) {
    val summary =
        if (row.calls == 0) {
            stringResource(R.string.process_messages, row.messages)
        } else {
            stringResource(R.string.process_messages_calls, row.messages, row.calls)
        }
    DisclosureRow(summary, row.expanded, "process-toggle-${row.firstKey}", onToggle = onToggle)
}

@Composable
@Suppress("FunctionName")
internal fun DisclosureRow(
    title: String,
    expanded: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onToggle: () -> Unit,
) {
    val pauseFollowing = LocalPauseTimelineFollowing.current
    val label = stringResource(if (expanded) SharedR.string.nav_expanded else SharedR.string.nav_collapsed)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) {
                if (!expanded) pauseFollowing()
                onToggle()
            }.semantics { stateDescription = label }
            .padding(horizontal = 12.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            painterResource(SharedR.drawable.ic_expand_summary),
            null,
            Modifier.size(16.dp).rotate(if (expanded) 180f else 0f),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
