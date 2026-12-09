package com.hilex.feature.conversation.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.hilex.feature.conversation.R
import com.hilex.ui.shared.SharedSheet
import com.hilex.ui.shared.indicatedHorizontalScroll
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName")
fun ComposerOptionRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().indicatedHorizontalScroll(rememberScrollState()).testTag("chat-options-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        content = content,
    )
}

/** Mode, delivery status, context and secondary actions share the composer's top edge. */
@Composable
@Suppress("FunctionName", "LongParameterList")
fun ComposerToolbar(
    mode: com.hilex.core.model.AgentMode,
    permissionContent: @Composable () -> Unit,
    headerStatus: @Composable () -> Unit,
    optionsContent: @Composable () -> Unit,
    contextIndicator: @Composable () -> Unit,
) {
    var options by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().testTag("chat-composer-header"), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).indicatedHorizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(modeLabel(mode)),
                Modifier.testTag("chat-current-mode"),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
            )
            permissionContent()
            headerStatus()
        }
        contextIndicator()
        IconButton({ options = true }, modifier = Modifier.size(48.dp).testTag("chat-composer-options")) {
            Icon(painterResource(SharedR.drawable.ic_more_vertical), stringResource(R.string.chat_composer_options))
        }
    }
    if (options) {
        SharedSheet(
            stringResource(R.string.chat_composer_options),
            "chat-composer-options",
            { options = false },
        ) {
            optionsContent()
        }
    }
}

@Composable
@Suppress("FunctionName")
fun ComposerOptionPill(content: @Composable () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        content = content,
    )
}

@Composable
@Suppress("FunctionName")
internal fun ComposerPluginStatus(
    names: List<String>,
    onClick: () -> Unit,
) {
    TextButton(
        onClick,
        Modifier.widthIn(max = 180.dp).testTag("composer-plugins-chip"),
        contentPadding = PaddingValues(horizontal = 4.dp),
    ) {
        Text(
            stringResource(R.string.composer_plugins, names.joinToString()),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
