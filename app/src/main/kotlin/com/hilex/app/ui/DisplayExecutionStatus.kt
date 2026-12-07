package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.feature.conversation.presentation.DisplayExecutionIssue
import com.hilex.feature.conversation.presentation.DisplayExecutionState
import com.hilex.feature.conversation.presentation.DisplayExecutionUi

internal fun displayExecutionLabel(state: DisplayExecutionState): Int =
    when (state) {
        DisplayExecutionState.CREATING -> R.string.display_live_creating
        DisplayExecutionState.ACTIVE -> R.string.display_live_active
        DisplayExecutionState.RELEASED -> R.string.display_live_released
        DisplayExecutionState.CONNECTION_LOST -> R.string.display_live_disconnected
        DisplayExecutionState.RELEASE_UNKNOWN -> R.string.display_live_release_unknown
        DisplayExecutionState.UNAVAILABLE -> R.string.display_live_unavailable
        DisplayExecutionState.UNKNOWN -> R.string.display_live_unknown
    }

internal fun displayIssueLabel(issue: DisplayExecutionIssue): Int =
    when (issue) {
        DisplayExecutionIssue.NO_VISIBLE_APP_WINDOW_OR_TASK -> R.string.display_reason_no_visible_app_window_or_task
        DisplayExecutionIssue.MULTIPLE_VISIBLE_TASKS -> R.string.display_reason_multiple_visible_tasks
        DisplayExecutionIssue.TASK_METADATA_UNAVAILABLE -> R.string.display_reason_task_metadata_unavailable
        DisplayExecutionIssue.SCOPED_WINDOW_UNCONFIRMED -> R.string.display_reason_scoped_window_unconfirmed
        DisplayExecutionIssue.TARGET_UNAVAILABLE -> R.string.display_reason_target_unavailable
        DisplayExecutionIssue.MAIN_DISPLAY_IN_USE -> R.string.display_reason_main_display_in_use
        DisplayExecutionIssue.BACKGROUND_ANDROID_UNSUPPORTED -> R.string.display_reason_background_android_unsupported
        DisplayExecutionIssue.BACKGROUND_BACKEND_UNAVAILABLE -> R.string.display_reason_background_backend_unavailable
        DisplayExecutionIssue.BACKGROUND_DISPLAY_STALE -> R.string.display_reason_background_display_stale
        DisplayExecutionIssue.BACKGROUND_DISPLAY_UNAVAILABLE -> R.string.display_reason_background_display_unavailable
    }

@Composable
@Suppress("FunctionName")
internal fun DisplayExecutionStatus(value: DisplayExecutionUi?) {
    if (value == null) return
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.small) {
        Column(
            Modifier
                .padding(8.dp)
                .testTag("display-live-${value.turnId}")
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(
                stringResource(displayExecutionLabel(value.state)),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            value.issue?.let { issue ->
                Text(stringResource(displayIssueLabel(issue)), style = MaterialTheme.typography.bodySmall)
            }
            value.lastObservedPackage?.let { target ->
                Text(
                    stringResource(R.string.display_live_target, target),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
