package com.hilex.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hilex.app.R
import com.hilex.ui.shared.R as SharedR

/** Transient chrome overlays the frame; its close target stays accessible at every window size. */
@Composable
@Suppress("FunctionName")
internal fun BackgroundPreviewHeader(
    title: String,
    modifier: Modifier,
    onFloat: (() -> Unit)?,
    onHide: () -> Unit,
) {
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("background-preview-controls"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val action =
                if (onFloat != null) {
                    Modifier
                        .clickable(onClick = onFloat, onClickLabel = stringResource(R.string.background_preview_float))
                        .testTag("background-preview-float")
                } else {
                    Modifier
                }
            Row(
                Modifier.weight(1f).then(action).heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onFloat != null) {
                    Icon(
                        painterResource(R.drawable.ic_preview_float),
                        stringResource(R.string.background_preview_float),
                        Modifier.padding(start = 4.dp).size(18.dp),
                    )
                }
                Text(
                    title,
                    Modifier.weight(1f).padding(start = 8.dp).testTag("background-preview-title"),
                    style =
                        MaterialTheme.typography.labelSmall.copy(
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onHide, Modifier.size(48.dp).testTag("background-preview-hide")) {
                Icon(
                    painterResource(SharedR.drawable.ic_close),
                    stringResource(R.string.background_preview_hide),
                    Modifier.size(20.dp),
                )
            }
        }
    }
}
