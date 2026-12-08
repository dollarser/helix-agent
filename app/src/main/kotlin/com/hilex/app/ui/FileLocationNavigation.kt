package com.hilex.app.ui

import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.app.R
import com.hilex.app.chat.ArtifactRowUi
import com.hilex.core.workspace.FileScopePath

internal const val FILE_LOCATION_ROUTE = "file-location?reference={reference}&directory={directory}"
internal val LocalFileLocation = staticCompositionLocalOf<((FileScopePath) -> Unit)?> { null }

internal fun fileLocationRoute(
    path: FileScopePath,
    directory: Boolean = false,
): String = "file-location?reference=${Uri.encode(path.toModelReference())}&directory=$directory"

@Composable
@Suppress("FunctionName")
internal fun ArtifactLocateAction(
    row: ArtifactRowUi,
    state: ArtifactAvailability,
) {
    val open = LocalFileLocation.current ?: return
    val path = row.parsedScopePath() ?: return
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    TextButton(
        { if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED) open(path) },
        enabled = state is ArtifactAvailability.Ready,
        modifier = Modifier.testTag("artifact-locate-${row.id}"),
    ) { Text(stringResource(R.string.files_locate)) }
}
