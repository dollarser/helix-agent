package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.presentation.ToolTimelineRow

@Composable
@Suppress("FunctionName")
fun ToolTimelineGroup(
    rows: List<ToolTimelineRow>,
    intents: ConversationIntents,
    currentTarget: String?,
) {
    val first = rows.first()
    var expanded by rememberSaveable(first.turnId, first.callId) { mutableStateOf(false) }
    val containsTarget = rows.any { it.timelineKey == currentTarget }
    LaunchedEffect(currentTarget, containsTarget) { if (containsTarget) expanded = true }
    Column(Modifier.fillMaxWidth().testTag("tool-group-${first.callId}")) {
        val action =
            remember(rows) {
                rows
                    .map { ToolPurpose.actionRes(it.toolName, it.requestSummary) }
                    .distinct()
                    .singleOrNull()
                    ?.takeUnless { it == R.string.tool_purpose_execute }
            }
        val title =
            if (action == null) {
                stringResource(if (expanded) R.string.tool_group_hide else R.string.tool_group_show, rows.size)
            } else {
                stringResource(R.string.tool_group_action, stringResource(action), rows.size)
            }
        DisclosureRow(title, expanded, "tool-group-toggle-${first.callId}") { expanded = !expanded }
        if (expanded) rows.forEach { ToolTimelineItem(it, intents, it.timelineKey == currentTarget) }
    }
}
